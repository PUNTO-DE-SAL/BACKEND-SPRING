package team.upao.dev.products.mapper;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import team.upao.dev.integrations.aws.service.S3Service;
import team.upao.dev.products.dto.ProductRequestDto;
import team.upao.dev.products.dto.ProductResponseDto;
import team.upao.dev.products.model.ProductModel;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
@RequiredArgsConstructor
public class ProductMapper {

    @Value("${cloud.aws.s3.bucket-name}")
    private String bucketName;

    @Value("${cloud.aws.region.static}")
    private String region;

    private final S3Service s3Service;

    private record SignedImage(String url, Instant renewAt) {}

    private final Map<String, SignedImage> signedImages = new ConcurrentHashMap<>();

    /**
     * URL presignada de S3 para la imagen de un producto. Se repite durante 12 horas: si cambiara
     * en cada respuesta, el navegador volvería a descargar la foto. Siempre le quedan al menos otras 12.
     */
    private String buildImageUrl(ProductModel product) {
        try {
            String productKey = getProductImageKey(product);
            Instant now = Instant.now();
            return signedImages.compute(productKey, (key, current) ->
                    current != null && now.isBefore(current.renewAt()) ? current : new SignedImage(
                            s3Service.generatePresignedUrl(bucketName, key, Duration.ofHours(24)),
                            now.plus(Duration.ofHours(12)))).url();
        } catch (Exception e) {
            // En caso de error, retornar URL directa como fallback
            String slug = slugify(product.getName());
            return String.format("https://%s.s3.%s.amazonaws.com/products/%s.webp",
                    bucketName, region, slug);
        }
    }

    /** Obtiene la clave (key) del objeto en S3 para una imagen de producto. */
    private String getProductImageKey(ProductModel product) {
        // Si ya tiene URL guardada, extraer la clave de ella
        if (product.getImageUrl() != null && !product.getImageUrl().isBlank()) {
            // Asumir formato: products/producto-name.webp
            if (product.getImageUrl().contains("products/")) {
                return product.getImageUrl().substring(product.getImageUrl().indexOf("products/"));
            }
            return product.getImageUrl();
        }
        // Construir desde el nombre del producto
        String slug = slugify(product.getName());
        return String.format("products/%s.webp", slug);
    }

    private String slugify(String name) {
        if (name == null)
            return "placeholder";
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

    public ProductModel toModel(ProductRequestDto dto) {
        return ProductModel.builder()
                .name(dto.getName())
                .description(dto.getDescription())
                .price(dto.getPrice())
                .productType(null)
                .active(dto.getActive() != null ? dto.getActive() : true)
                .available(dto.getAvailable() != null ? dto.getAvailable() : true)
                .build();
    }

    public List<ProductModel> toModel(List<ProductRequestDto> dtos) {
        return dtos.stream().map(this::toModel).toList();
    }

    public ProductResponseDto toDto(ProductModel product) {
        // Stock directo desde el FK inventory_id (solo para bebidas/descartables)
        java.math.BigDecimal stock = null;
        java.math.BigDecimal minStock = null;
        if (product.getInventoryItem() != null) {
            stock = product.getInventoryItem().getQuantity();
            minStock = product.getInventoryItem().getMinStock();
        }

        return ProductResponseDto.builder()
                .id(product.getId())
                .name(product.getName())
                .description(product.getDescription())
                .price(product.getPrice())
                .productTypeId(product.getProductType().getId())
                .productTypeName(product.getProductType().getName())
                .active(product.getActive())
                .available(product.getAvailable())
                .imageUrl(buildImageUrl(product))
                .withoutRecipe(product.getWithoutRecipe())
                .stock(stock)
                .minStock(minStock)
                .build();
    }

    public List<ProductResponseDto> toDto(List<ProductModel> products) {
        return products.stream().map(this::toDto).toList();
    }
}
