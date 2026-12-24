package team.upao.dev.products.repository;

import team.upao.dev.common.utils.SearchText;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import team.upao.dev.products.model.ProductModel;
import team.upao.dev.products.model.ProductTypeModel;

import java.util.List;
import java.util.Optional;

@Repository
public interface IProductRepository extends JpaRepository<ProductModel, Long> {
    boolean existsByProductTypeId(Long productTypeId);

    @Transactional
    @Modifying
    @Query("UPDATE ProductModel p SET p.imageUrl = :imageUrl WHERE p.id = :id")
    void updateImageUrlById(@Param("id") Long id, @Param("imageUrl") String imageUrl);

    Optional<ProductModel> findByNameIgnoreCase(String name);
    @Query("SELECT p FROM ProductModel p WHERE" + SearchText.FOLD + "p.name" + SearchText.END_FOLD + "LIKE :pattern ESCAPE '!' ORDER BY p.name")
    List<ProductModel> searchByName(@Param("pattern") String pattern);
    boolean existsByName(String name);
    @Modifying(clearAutomatically = true)
    @Query("update ProductModel p set p.name=:name where p.id=:id")
    @NonNull
    void updateNameById(@Param(value = "id") Long id, @Param(value = "name") String name);

    @Modifying(clearAutomatically = true)
    @Query("update ProductModel p set p.price=:price where p.id=:id")
    @NonNull
    void updatePriceById(@Param(value = "id") Long id, @Param(value = "price") Double price);

    @Modifying(clearAutomatically = true)
    @Query("update ProductModel p set p.description=:description where p.id=:id")
    @NonNull
    void updateDescriptionById(@Param(value = "id") Long id, @Param(value = "description") String description);

    @Modifying(clearAutomatically = true)
    @Query("update ProductModel p set p.productType=:productType where p.id=:id")
    @NonNull
    void updateProductTypeById(@Param(value = "id") Long id, @Param(value = "productType") ProductTypeModel productType);

    @Modifying(clearAutomatically = true)
    @Query("update ProductModel p set p.active=:active where p.id=:id")
    @NonNull
    void updateActiveById(@Param(value = "id") Long id, @Param(value = "active") Boolean active);

    @Modifying(clearAutomatically = true)
    @Query("update ProductModel p set p.available=:available where p.id=:id")
    @NonNull
    void updateAvailableById(@Param(value = "id") Long id, @Param(value = "available") Boolean available);

    Page<ProductModel> findAllByActiveTrue(Pageable pageable);
    Page<ProductModel> findAllByProductTypeIdAndActiveTrue(Long productTypeId, Pageable pageable);
    boolean existsByNameIgnoreCaseAndActiveTrueAndIdNot(String name, Long id);
    Optional<ProductModel> findFirstByNameIgnoreCaseAndActiveFalseOrderByIdDesc(String name);
}
