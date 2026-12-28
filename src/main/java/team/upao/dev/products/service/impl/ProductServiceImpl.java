package team.upao.dev.products.service.impl;

import team.upao.dev.common.utils.SearchText;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import team.upao.dev.common.dto.PaginationRequestDto;
import team.upao.dev.common.dto.PaginationResponseDto;
import team.upao.dev.common.utils.AfterCommit;
import team.upao.dev.common.utils.ImageFormat;
import team.upao.dev.common.utils.PaginationUtils;
import team.upao.dev.exceptions.DuplicateResourceException;
import team.upao.dev.exceptions.ResourceNotFoundException;
import team.upao.dev.inventory.dto.ProductInventoryRequestDto;
import team.upao.dev.inventory.dto.ProductInventoryResponseDto;
import team.upao.dev.inventory.dto.ProductInventoryUpdateDto;
import team.upao.dev.inventory.dto.InventoryRequestDto;
import team.upao.dev.inventory.dto.InventoryResponseDto;
import team.upao.dev.inventory.dto.InventoryUpdateDto;
import team.upao.dev.inventory.enums.InventoryType;
import team.upao.dev.inventory.enums.UnitOfMeasure;
import team.upao.dev.inventory.service.ProductInventoryService;
import team.upao.dev.inventory.service.InventoryService;
import team.upao.dev.products.dto.ProductRequestDto;
import team.upao.dev.products.dto.ProductResponseDto;
import team.upao.dev.products.dto.RecipeItemDto;
import team.upao.dev.products.mapper.ProductMapper;
import team.upao.dev.products.model.ProductModel;
import team.upao.dev.products.model.ProductTypeModel;
import team.upao.dev.products.repository.IProductRepository;
import team.upao.dev.products.service.ProductService;
import team.upao.dev.products.service.ProductTypeService;
import team.upao.dev.integrations.aws.service.S3Service;
import team.upao.dev.inventory.model.InventoryModel;
import team.upao.dev.inventory.repository.IInventoryRepository;
import team.upao.dev.websocket.dto.WsProductEvent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import software.amazon.awssdk.core.exception.SdkException;

@Service
@Slf4j
@RequiredArgsConstructor
public class ProductServiceImpl implements ProductService {
    /** Fotos subidas desde el sistema; las demás se llaman como su producto y las asigna {@link #syncImagesFromS3()}. */
    private static final String UPLOADS_PREFIX = "products/uploads/";
    private static final int MAX_IMAGE_BYTES = 5 * 1024 * 1024;

    private final IProductRepository productRepository;
    private final ProductTypeService productTypeService;
    private final ProductMapper productMapper;
    private final ProductInventoryService productInventoryService;
    private final InventoryService inventoryService;
    private final S3Service s3Service;
    private final IInventoryRepository inventoryRepository;
    private final SimpMessagingTemplate messagingTemplate;

    @Value("${cloud.aws.s3.bucket-name}")
    private String bucketName;

    @Value("${cloud.aws.region.static}")
    private String region;

    @Override
    public List<ProductResponseDto> findByIds(List<Long> ids) {
        // También los eliminados: un pedido abierto puede tenerlos
        return productMapper.toDto(productRepository.findAllById(ids));
    }

    @Override
    public PaginationResponseDto<ProductResponseDto> findAll(PaginationRequestDto requestDto) {
        return toPage(productRepository.findAllByActiveTrue(PaginationUtils.getPageable(requestDto)));
    }

    @Override
    public PaginationResponseDto<ProductResponseDto> findAllByProductTypeId(Long productTypeId, PaginationRequestDto requestDto) {
        return toPage(productRepository.findAllByProductTypeIdAndActiveTrue(productTypeId, PaginationUtils.getPageable(requestDto)));
    }

    private PaginationResponseDto<ProductResponseDto> toPage(Page<ProductModel> entities) {
        return new PaginationResponseDto<>(
                productMapper.toDto(entities.getContent()),
                entities.getTotalPages(),
                entities.getTotalElements(),
                entities.getSize(),
                entities.getNumber() + 1,
                entities.isEmpty()
        );
    }

    @Override
    public ProductResponseDto findByName(String name) {
        ProductModel product = productRepository
                .findByNameIgnoreCase(name).stream().filter(p -> Boolean.TRUE.equals(p.getActive()))
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Product not found with name: " + name));

        return productMapper.toDto(product);
    }

    @Override
    public List<ProductResponseDto> findByNameContaining(String name) {
        List<ProductModel> products = productRepository.searchByName(SearchText.contains(name));

        return productMapper.toDto(products)
                .stream()
                .filter(p -> Boolean.TRUE.equals(p.getActive()))
                .toList();
    }

    @Override
    public ProductResponseDto findById(Long id) {
        ProductModel product = productRepository
                .findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found with id: " + id));

        return productMapper.toDto(product);
    }

    @Override
    public ProductModel findModelById(Long id) {
        return productRepository
                .findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found with id: " + id));
    }

    @Override
    public boolean existsByName(String name) {
        return productRepository.existsByName(name);
    }

    @Override
    @Transactional
    public ProductResponseDto create(ProductRequestDto product) {
        product.setName(product.getName().trim());
        requireFreeName(product.getName(), -1L);
        // El nombre de un producto eliminado lo recupera, con su historial de ventas
        Optional<ProductModel> deleted = productRepository.findFirstByNameIgnoreCaseAndActiveFalseOrderByIdDesc(product.getName());
        if (deleted.isPresent()) return restore(deleted.get().getId(), product);

        ProductModel productModel = productMapper.toModel(product);
        ProductTypeModel productType = productTypeService.findModelById(product.getProductTypeId());

        productModel.setProductType(productType);
        productModel.setWithoutRecipe(Boolean.TRUE.equals(product.getWithoutRecipe()) && !hasOwnStock(productType));

        productRepository.save(productModel);
        publishChange("PRODUCT_CHANGED", productModel);

        String productTypeName = productType.getName().toUpperCase();
        
        // Si es BEBIDAS o DESCARTABLES, crear registro en inventario y relación automática
        if (productTypeName.equals("BEBIDAS") || productTypeName.equals("DESCARTABLES")) {
            log.info("Creating inventory entry for {} product: {}", productTypeName, product.getName());
            
            // Determinar el tipo de inventario según el tipo de producto
            InventoryType inventoryType = productTypeName.equals("BEBIDAS") 
                    ? InventoryType.BEVERAGE 
                    : InventoryType.DISPOSABLE;
            
            // Crear el item en inventario con la cantidad inicial
            InventoryRequestDto inventoryRequest = InventoryRequestDto.builder()
                    .name(product.getName())
                    .quantity(product.getInitialQuantity() != null ? product.getInitialQuantity() : java.math.BigDecimal.ZERO)
                    .minStock(product.getMinStock())
                    .type(inventoryType)
                    .unitOfMeasure(UnitOfMeasure.UNIDAD) // Bebidas y descartables siempre en UNIDAD
                    .build();
            
            InventoryResponseDto inventoryCreated = inventoryService.create(inventoryRequest);
            log.info("Inventory item created with ID: {}", inventoryCreated.getId());

            // Crear la relación producto-inventario con cantidad 1 (se descuenta 1 por cada venta)
            ProductInventoryRequestDto relationRequest = ProductInventoryRequestDto.builder()
                    .productId(productModel.getId())
                    .inventoryId(inventoryCreated.getId())
                    .quantity(java.math.BigDecimal.ONE)
                    .unitOfMeasure(UnitOfMeasure.UNIDAD)
                    .build();

            productInventoryService.createProductInventory(relationRequest);
            log.info("Product-Inventory relation created for product: {}", productModel.getId());

            // Vincular directamente el inventoryItem en el producto (elimina lookup por nombre)
            InventoryModel inventoryModel = inventoryRepository.findById(inventoryCreated.getId()).orElse(null);
            if (inventoryModel != null) {
                productModel.setInventoryItem(inventoryModel);
                productRepository.save(productModel);
            }
            
        } else if (product.getRecipe() != null && !product.getRecipe().isEmpty()) {
            // Para platos (ENTRADAS, SEGUNDOS, CARTA), crear receta con ingredientes
            for (RecipeItemDto item : product.getRecipe()) {
                ProductInventoryRequestDto inventoryRequest = ProductInventoryRequestDto.builder()
                        .productId(productModel.getId())
                        .inventoryId(item.getInventoryId())
                        .quantity(item.getQuantity())
                        .unitOfMeasure(item.getUnitOfMeasure())
                        .build();
                productInventoryService.createProductInventory(inventoryRequest);
            }
        }

        return productMapper.toDto(productModel);
    }

    private static boolean hasOwnStock(ProductTypeModel type) {
        return List.of("BEBIDAS", "DESCARTABLES").contains(type.getName().toUpperCase());
    }

    private void requireFreeName(String name, Long id) {
        if (productRepository.existsByNameIgnoreCaseAndActiveTrueAndIdNot(name, id)) {
            throw new DuplicateResourceException("Ya existe un producto llamado " + name);
        }
    }

    /** El stock lleva el nombre de su producto: con el anterior, ese nombre quedaría ocupado y los avisos saldrían con él. */
    private void renameStock(ProductModel product) {
        InventoryModel stock = product.getInventoryItem();
        if (stock == null || stock.getName().equals(product.getName())) return;
        if (inventoryRepository.existsByNameIgnoreCaseAndIdNot(product.getName(), stock.getId())) {
            throw new DuplicateResourceException("Ya existe " + product.getName() + " en el inventario");
        }
        inventoryService.update(stock.getId(), InventoryUpdateDto.builder().name(product.getName()).build());
    }

    private ProductResponseDto restore(Long id, ProductRequestDto product) {
        log.info("Se recupera el producto eliminado {}", id);
        product.setActive(true);
        product.setAvailable(product.getAvailable() == null || product.getAvailable());
        product.setWithoutRecipe(Boolean.TRUE.equals(product.getWithoutRecipe()));
        if (product.getRecipe() == null) product.setRecipe(List.of());
        update(id, product);

        InventoryModel stock = findModelById(id).getInventoryItem();
        if (stock != null) {
            inventoryService.update(stock.getId(), InventoryUpdateDto.builder()
                    .quantity(product.getInitialQuantity() != null ? product.getInitialQuantity() : java.math.BigDecimal.ZERO)
                    .minStock(product.getMinStock())
                    .build());
        }
        return productMapper.toDto(findModelById(id));
    }

    /** Avisa a las demás pantallas para que recarguen el catálogo. */
    private void publishChange(String type, ProductModel product) {
        WsProductEvent event = WsProductEvent.builder()
                .type(type)
                .productId(product.getId())
                .productName(product.getName())
                .available(Boolean.TRUE.equals(product.getActive()) && Boolean.TRUE.equals(product.getAvailable()))
                .build();
        AfterCommit.run(() -> {
            try {
                messagingTemplate.convertAndSend("/topic/products", event);
            } catch (Exception e) {
                log.warn("No se pudo publicar evento WS de producto: {}", e.getMessage());
            }
        });
    }

    @Override
    @Transactional
    public ProductResponseDto update(Long id, ProductRequestDto product) {
        ProductModel productExisting = findModelById(id);
        product.setName(product.getName().trim());
        if (!productExisting.getName().equalsIgnoreCase(product.getName())) requireFreeName(product.getName(), id);
        publishChange("PRODUCT_CHANGED", productExisting);
        
        // Detectar cambio de categoría
        Long oldTypeId = productExisting.getProductType().getId();
        Long newTypeId = product.getProductTypeId();
        boolean categoryChanged = newTypeId != null && !newTypeId.equals(oldTypeId);
        
        // Obtener nombres de categorías para determinar el tipo de cambio
        String oldTypeName = productExisting.getProductType().getName().toUpperCase();
        boolean wasPlato = oldTypeName.equals("ENTRADAS") || oldTypeName.equals("SEGUNDOS") || oldTypeName.equals("CARTA");
        boolean wasBeverageOrDisposable = oldTypeName.equals("BEBIDAS") || oldTypeName.equals("DESCARTABLES");
        
        String newTypeName = "";
        boolean willBePlato = false;
        boolean willBeBeverageOrDisposable = false;
        
        if (newTypeId != null) {
            ProductTypeModel newType = productTypeService.findModelById(newTypeId);
            newTypeName = newType.getName().toUpperCase();
            willBePlato = newTypeName.equals("ENTRADAS") || newTypeName.equals("SEGUNDOS") || newTypeName.equals("CARTA");
            willBeBeverageOrDisposable = newTypeName.equals("BEBIDAS") || newTypeName.equals("DESCARTABLES");
        }

        productExisting.setName(product.getName());
        productExisting.setDescription(product.getDescription());
        productExisting.setPrice(product.getPrice());
        productExisting.setAvailable(product.getAvailable() != null ? product.getAvailable() : true);
        productExisting.setActive(product.getActive() != null ? product.getActive() : true);
        
        // Actualizar tipo de producto si cambió
        if (categoryChanged) {
            ProductTypeModel newProductType = productTypeService.findModelById(newTypeId);
            productExisting.setProductType(newProductType);
            log.info("Category changed from {} to {} for product {}", oldTypeName, newTypeName, id);
        }

        if (product.getWithoutRecipe() != null) productExisting.setWithoutRecipe(product.getWithoutRecipe());
        if (hasOwnStock(productExisting.getProductType())) productExisting.setWithoutRecipe(false);

        productRepository.save(productExisting);
        
        // Manejar cambio de categoría
        if (categoryChanged) {
            List<ProductInventoryResponseDto> existingRecipeList = productInventoryService.getRecipeByProductId(id);
            
            if (wasBeverageOrDisposable && willBePlato) {
                // De bebida/descartable a plato: eliminar inventario asociado
                log.info("Changing from beverage/disposable to dish - removing inventory association");
                Long ownStockId = productExisting.getInventoryItem() != null ? productExisting.getInventoryItem().getId() : null;
                // Limpiar el vínculo directo inventory_id del producto
                productExisting.setInventoryItem(null);
                for (ProductInventoryResponseDto existing : existingRecipeList) {
                    productInventoryService.deleteProductInventory(existing.getId());
                    if (existing.getInventoryId().equals(ownStockId)) {
                        try {
                            inventoryService.delete(existing.getInventoryId());
                            log.info("Deleted inventory {} for product {}", existing.getInventoryId(), id);
                        } catch (Exception e) {
                            log.warn("Could not delete inventory {}: {}", existing.getInventoryId(), e.getMessage());
                        }
                    }
                }
            } else if (wasPlato && willBeBeverageOrDisposable) {
                // De plato a bebida/descartable: eliminar receta y crear inventario
                log.info("Changing from dish to beverage/disposable - removing recipe and creating inventory");
                for (ProductInventoryResponseDto existing : existingRecipeList) {
                    productInventoryService.deleteProductInventory(existing.getId());
                }
                
                // Crear nuevo inventory para el producto
                InventoryType invType = newTypeName.equals("BEBIDAS") ? InventoryType.BEVERAGE : InventoryType.DISPOSABLE;
                InventoryRequestDto inventoryRequest = InventoryRequestDto.builder()
                        .name(productExisting.getName())
                        .quantity(product.getInitialQuantity() != null ? product.getInitialQuantity() : java.math.BigDecimal.ZERO)
                        .minStock(product.getMinStock())
                        .type(invType)
                        .unitOfMeasure(UnitOfMeasure.UNIDAD)
                        .build();
                InventoryResponseDto createdInventory = inventoryService.create(inventoryRequest);
                
                // Crear relación product_inventory
                ProductInventoryRequestDto piRequest = ProductInventoryRequestDto.builder()
                        .productId(id)
                        .inventoryId(createdInventory.getId())
                        .quantity(java.math.BigDecimal.ONE)
                        .unitOfMeasure(UnitOfMeasure.UNIDAD)
                        .build();
                productInventoryService.createProductInventory(piRequest);
                log.info("Created inventory {} and product_inventory for product {}", createdInventory.getId(), id);

                // Vincular el inventoryItem directamente en el producto
                InventoryModel newInvModel = inventoryRepository.findById(createdInventory.getId()).orElse(null);
                if (newInvModel != null) {
                    productExisting.setInventoryItem(newInvModel);
                }

                return productMapper.toDto(productExisting);
            } else if (wasBeverageOrDisposable && willBeBeverageOrDisposable) {
                // De bebida a descartable o viceversa: actualizar tipo en inventory
                log.info("Changing between beverage/disposable - updating inventory type");
                for (ProductInventoryResponseDto existing : existingRecipeList) {
                    InventoryType newInvType = newTypeName.equals("BEBIDAS") ? InventoryType.BEVERAGE : InventoryType.DISPOSABLE;
                    inventoryService.update(existing.getInventoryId(), 
                        team.upao.dev.inventory.dto.InventoryUpdateDto.builder()
                            .type(newInvType)
                            .build());
                }
            }
        }

        if (willBeBeverageOrDisposable) renameStock(productExisting);

        // Update Recipe (solo para platos)
        if (product.getRecipe() != null && !willBeBeverageOrDisposable) {
            log.info("Updating recipe for product {}. New recipe size: {}", id, product.getRecipe().size());
            
            List<ProductInventoryResponseDto> existingRecipeList = productInventoryService.getRecipeByProductId(id);
            log.info("Existing recipe size: {}", existingRecipeList.size());
            
            Map<Long, ProductInventoryResponseDto> existingRecipeMap = existingRecipeList.stream()
                    .collect(Collectors.toMap(ProductInventoryResponseDto::getInventoryId, Function.identity(), (a, b) -> a));
            
            List<RecipeItemDto> newRecipe = product.getRecipe();
            Set<Long> newInventoryIds = newRecipe.stream()
                    .map(RecipeItemDto::getInventoryId)
                    .collect(Collectors.toSet());

            // 1. Delete items not in new recipe
            for (ProductInventoryResponseDto existing : existingRecipeList) {
                if (!newInventoryIds.contains(existing.getInventoryId())) {
                    log.info("Deleting recipe item: {}", existing.getId());
                    productInventoryService.deleteProductInventory(existing.getId());
                }
            }

            // 2. Create or Update items
            for (RecipeItemDto newItem : newRecipe) {
                ProductInventoryResponseDto existing = existingRecipeMap.get(newItem.getInventoryId());

                if (existing == null) {
                    log.info("Creating new recipe item for inventory: {}", newItem.getInventoryId());
                    // Create
                    ProductInventoryRequestDto createRequest = ProductInventoryRequestDto.builder()
                            .productId(id)
                            .inventoryId(newItem.getInventoryId())
                            .quantity(newItem.getQuantity())
                            .unitOfMeasure(newItem.getUnitOfMeasure())
                            .build();
                    productInventoryService.createProductInventory(createRequest);
                } else {
                    // Update if changed
                    // Use compareTo for BigDecimal to ignore scale differences (e.g. 1.00 vs 1)
                    boolean quantityChanged = existing.getQuantity().compareTo(newItem.getQuantity()) != 0;
                    boolean unitChanged = !existing.getUnitOfMeasure().equals(newItem.getUnitOfMeasure());
                    
                    if (quantityChanged || unitChanged) {
                        log.info("Updating recipe item: {}. Qty changed: {}, Unit changed: {}", 
                                existing.getId(), quantityChanged, unitChanged);
                        
                        ProductInventoryUpdateDto updateRequest = ProductInventoryUpdateDto.builder()
                                .quantity(newItem.getQuantity())
                                .unitOfMeasure(newItem.getUnitOfMeasure())
                                .build();
                        productInventoryService.updateProductInventory(existing.getId(), updateRequest);
                    }
                }
            }
        } else {
            log.info("No recipe provided for update (null)");
        }        return productMapper.toDto(productExisting);
    }

    @Override
    @Transactional
    public ProductResponseDto partialUpdate(Long id, ProductResponseDto product) {
        findModelById(id);

        if (product.getName() != null && !product.getName().isBlank()) {
            updateNameById(id, product.getName());
        }

        if (product.getPrice() != null && product.getPrice() >= 0) {
            updatePriceById(id, product.getPrice());
        }

        if (product.getDescription() != null && !product.getDescription().isBlank()) {
            updateDescriptionById(id, product.getDescription());
        }

        if (product.getProductTypeId() != null) {
            Long productTypeId = productTypeService.findModelById(product.getProductTypeId()).getId();
            updateProductTypeById(id, productTypeId);
        }

        if (product.getActive() != null) {
            updateActiveById(id, product.getActive());
        }

        if (product.getAvailable() != null) {
            updateAvailableById(id, product.getAvailable());
        }

        ProductModel productExisting = findModelById(id);

        return productMapper.toDto(productExisting);
    }

    @Override
    @Transactional
    public void updateNameById(Long id, String name) {
        this.findById(id);

        if (existsByName(name)) {
            throw new DuplicateResourceException("Product with name: " + name + " already exists");
        }

        this.productRepository.updateNameById(id, name);
    }

    @Override
    @Transactional
    public void updatePriceById(Long id, Double price) {
        this.findById(id);

        if (price < 0) {
            throw new IllegalArgumentException("Price cannot be negative");
        }

        this.productRepository.updatePriceById(id, price);
    }

    @Override
    @Transactional
    public void updateDescriptionById(Long id, String description) {
        this.findById(id);

        if (description == null || description.isBlank()) {
            throw new IllegalArgumentException("Description cannot be null or empty");
        }

        this.productRepository.updateDescriptionById(id, description);
    }

    @Override
    @Transactional
    public void updateProductTypeById(Long id, Long productTypeId) {
        this.findById(id);
        ProductTypeModel productType = productTypeService.findModelById(productTypeId);

        this.productRepository.updateProductTypeById(id, productType);
    }

    @Override
    @Transactional
    public void updateAvailableById(Long id, Boolean available) {
        ProductResponseDto product = this.findById(id);

        if (available == null) {
            throw new IllegalArgumentException("Available status cannot be null");
        }

        this.productRepository.updateAvailableById(id, available);

        // Notificar en tiempo real
        try {
            WsProductEvent event = WsProductEvent.builder()
                    .type("PRODUCT_AVAILABILITY")
                    .productId(id)
                    .productName(product.getName())
                    .available(available)
                    .build();
            AfterCommit.run(() -> messagingTemplate.convertAndSend("/topic/products", event));
        } catch (Exception e) {
            log.warn("No se pudo publicar evento WS de producto: {}", e.getMessage());
        }
    }

    @Override
    @Transactional
    public void updateActiveById(Long id, Boolean active) {
        this.findById(id);

        if (active == null) {
            throw new IllegalArgumentException("Active status cannot be null");
        }

        this.productRepository.updateActiveById(id, active);
    }

    @Override
    @Transactional
    public String delete(Long id) {
        ProductModel product = this.findModelById(id);
        product.setActive(false);
        productRepository.save(product);
        publishChange("PRODUCT_CHANGED", product);
        return "Product with id " + id + " has been marked as unavailable.";
    }

    /** Sin transacción: no retiene una conexión de la base mientras responde S3. */
    @Override
    public ProductResponseDto updateImage(Long id, byte[] image) {
        ProductModel product = findModelById(id);
        if (image.length > MAX_IMAGE_BYTES) {
            throw new IllegalArgumentException("La foto no puede pesar más de 5 MB");
        }
        ImageFormat format = ImageFormat.detect(image)
                .orElseThrow(() -> new IllegalArgumentException("La foto debe ser una imagen PNG, JPG o WEBP"));

        // Un nombre nuevo cada vez: con el mismo, los navegadores seguirían mostrando la foto anterior
        String key = UPLOADS_PREFIX + id + "-" + UUID.randomUUID() + "." + format.subtype();
        try {
            s3Service.upload(key, image, format.mimeType());
        } catch (SdkException e) {
            log.error("No se pudo guardar la foto del producto {} en S3", id, e);
            throw new IllegalStateException("No se pudo guardar la foto. Inténtalo de nuevo");
        }
        String imageUrl = imageUrl(key);
        productRepository.updateImageUrlById(id, imageUrl);
        product.setImageUrl(imageUrl);
        publishChange("PRODUCT_CHANGED", product);
        return productMapper.toDto(product);
    }

    private String imageUrl(String key) {
        return String.format("https://%s.s3.%s.amazonaws.com/%s", bucketName, region, key);
    }

    /** Sin transacción: no retiene una conexión de la base mientras responde S3. */
    @Override
    public int syncImagesFromS3() {
        log.info("Iniciando sincronización de imágenes de productos con S3...");

        // 1. Listar todos los objetos bajo el prefijo "products/"
        List<String> s3Keys = s3Service.listObjectKeys("products/");
        log.info("Objetos encontrados en S3 bajo 'products/': {}", s3Keys.size());

        // Construir un Set con solo los nombres de archivo (sin el prefijo)
        java.util.Set<String> s3FileNames = s3Keys.stream()
                .map(key -> key.replace("products/", "").toLowerCase())
                .collect(java.util.stream.Collectors.toSet());

        log.debug("Archivos en S3: {}", s3FileNames);

        // 2. Obtener todos los productos activos
        List<ProductModel> products = productRepository.findAll();
        int updated = 0;

        for (ProductModel product : products) {
            // La foto que alguien subió manda sobre la que coincide por nombre
            if (product.getImageUrl() != null && product.getImageUrl().contains(UPLOADS_PREFIX)) continue;

            String slug = slugify(product.getName());
            String expectedFileName = slug + ".webp";

            if (s3FileNames.contains(expectedFileName)) {
                String newImageUrl = imageUrl("products/" + expectedFileName);

                if (!newImageUrl.equals(product.getImageUrl())) {
                    productRepository.updateImageUrlById(product.getId(), newImageUrl);
                    updated++;
                    log.info("Imagen actualizada: '{}' → {}", product.getName(), newImageUrl);
                }
            } else {
                log.debug("Sin imagen en S3 para: '{}' (buscado: {})", product.getName(), expectedFileName);
            }
        }

        log.info("Sincronización completada. {} producto(s) actualizados.", updated);
        return updated;
    }

    private String slugify(String name) {
        if (name == null) return "placeholder";
        return name.toLowerCase()
                .trim()
                .replaceAll("[áàäâ]", "a")
                .replaceAll("[éèëê]", "e")
                .replaceAll("[íìïî]", "i")
                .replaceAll("[óòöô]", "o")
                .replaceAll("[úùüû]", "u")
                .replaceAll("[^a-z0-9ñ]+", "-")
                .replaceAll("^-+|-+$", "");
    }
}
