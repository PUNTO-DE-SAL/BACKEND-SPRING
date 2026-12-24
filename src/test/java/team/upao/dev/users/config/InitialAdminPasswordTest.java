package team.upao.dev.users.config;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import team.upao.dev.users.model.UserModel;
import team.upao.dev.users.repository.IUserRepository;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class InitialAdminPasswordTest {
    private static final String INITIAL = "Clave-Prueba-123";

    private final IUserRepository users = mock(IUserRepository.class);
    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();
    private final PasswordEncoder encoder = new BCryptPasswordEncoder(4);

    @Test
    void replacesTheSeededPassword() {
        UserModel admin = admin(InitialAdminPassword.SEEDED_HASH);

        start(INITIAL, "production");

        assertTrue(encoder.matches(INITIAL, admin.getPassword()));
        verify(users).save(admin);
    }

    @Test
    void keepsAPasswordThatWasAlreadyChanged() {
        String own = encoder.encode("elegida-por-el-dueno");
        UserModel admin = admin(own);

        start(INITIAL, "production");

        assertEquals(own, admin.getPassword());
        verify(users, never()).save(any());
    }

    @Test
    void doesNotStartDeployedWithTheSeededPassword() {
        admin(InitialAdminPassword.SEEDED_HASH);

        assertThrows(IllegalStateException.class, () -> start("", "production"));
        assertThrows(IllegalStateException.class, () -> start("sin-mayusculas-1", "production"));
        verify(users, never()).save(any());
    }

    @Test
    void allowsTheSeededPasswordInDevelopment() {
        admin(InitialAdminPassword.SEEDED_HASH);

        assertDoesNotThrow(() -> start("", ""));
        verify(users, never()).save(any());
    }

    @Test
    void recognizesTheHashOfTheMigration() throws Exception {
        String seed = Files.readString(Path.of("src/main/resources/db/migration/V5__seed_init_data.sql"));

        assertTrue(seed.contains(InitialAdminPassword.SEEDED_HASH));
    }

    private UserModel admin(String hash) {
        UserModel admin = UserModel.builder().username("admin").password(hash).build();
        when(users.findByUsername("admin")).thenReturn(Optional.of(admin));
        return admin;
    }

    private void start(String password, String environment) {
        new InitialAdminPassword(users, encoder, validator, password, environment).afterSingletonsInstantiated();
    }
}
