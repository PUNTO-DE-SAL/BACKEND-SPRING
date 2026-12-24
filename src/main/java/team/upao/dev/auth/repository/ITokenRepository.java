package team.upao.dev.auth.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import team.upao.dev.auth.model.TokenModel;

import java.time.Instant;
import java.util.Optional;

public interface ITokenRepository extends JpaRepository<TokenModel, Long> {
    Optional<TokenModel> findByToken(String jwt);

    @Modifying
    @Transactional
    @Query("UPDATE TokenModel t SET t.revoked = true, t.expired = true WHERE t.sessionId = :sessionId")
    void revokeSession(@Param("sessionId") String sessionId);

    @Modifying
    @Transactional
    @Query("UPDATE TokenModel t SET t.revoked = true, t.expired = true WHERE t.user.id = :userId AND t.sessionId <> :sessionId")
    void revokeOtherSessions(@Param("userId") Long userId, @Param("sessionId") String sessionId);

    @Modifying
    @Transactional
    @Query("DELETE FROM TokenModel t WHERE t.user.id = :userId AND t.expiresAt < :now")
    void deleteExpired(@Param("userId") Long userId, @Param("now") Instant now);
}
