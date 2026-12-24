package team.upao.dev.customers.repository;

import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import team.upao.dev.common.utils.SearchText;
import team.upao.dev.customers.model.CustomerModel;

import java.util.List;
import java.util.Optional;

@Repository
public interface ICustomerRepository extends JpaRepository<CustomerModel, Long> {
    Optional<CustomerModel> findByEmail(String email);
    Optional<CustomerModel> findByPhone(String phone);
    List<CustomerModel> findByDocumentNumberContaining(String documentNumber, Limit limit);

    @Query("SELECT c FROM CustomerModel c WHERE" + SearchText.CUSTOMER + "LIKE :pattern ESCAPE '!' ORDER BY c.name, c.lastname, c.id")
    List<CustomerModel> search(@Param("pattern") String pattern, Limit limit);

    @Query("SELECT c FROM CustomerModel c" +
            " LEFT JOIN PaymentModel p ON c.id = p.customer.id " +
            " WHERE c.id = :customerId")
    Optional<CustomerModel> findByOrderIdInPaymentModel(@Param("customerId") Long customerId);
}
