package team.upao.dev.payments.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import team.upao.dev.payments.enums.PaymentType;
import team.upao.dev.payments.model.WalletQrModel;

@Repository
public interface IWalletQrRepository extends JpaRepository<WalletQrModel, PaymentType> {
}
