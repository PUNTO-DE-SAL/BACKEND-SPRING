package team.upao.dev.users.config;

import jakarta.validation.Validator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import team.upao.dev.auth.dto.LoginDto;
import team.upao.dev.users.model.UserModel;
import team.upao.dev.users.repository.IUserRepository;

/**
 * La migración V5 crea "admin" con una contraseña conocida (el repositorio es público).
 * Se reemplaza por ADMIN_INITIAL_PASSWORD antes de que el servidor acepte peticiones.
 * Una contraseña ya cambiada no se vuelve a tocar.
 */
@Slf4j
@Component
public class InitialAdminPassword implements SmartInitializingSingleton {
    static final String SEEDED_HASH = "$2a$12$b8bevAwTSbkRUuWftiqli.aNmCzn5IFryaYgr8e1VWjbTCQWZtkE6";

    private final IUserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final Validator validator;
    private final String initialPassword;
    private final boolean deployed;

    public InitialAdminPassword(
            IUserRepository userRepository,
            PasswordEncoder passwordEncoder,
            Validator validator,
            @Value("${app.admin.initial-password}") String initialPassword,
            @Value("${app.deploy-environment}") String deployEnvironment) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.validator = validator;
        this.initialPassword = initialPassword;
        this.deployed = !deployEnvironment.isBlank();
    }

    @Override
    public void afterSingletonsInstantiated() {
        userRepository.findByUsername("admin")
                .filter(admin -> SEEDED_HASH.equals(admin.getPassword()))
                .ifPresent(this::replacePassword);
    }

    private void replacePassword(UserModel admin) {
        if (initialPassword.isBlank()) {
            if (deployed) {
                throw new IllegalStateException(
                        "El usuario admin conserva la contraseña de ejemplo: define ADMIN_INITIAL_PASSWORD");
            }
            log.warn("El usuario admin usa la contraseña de ejemplo (solo para desarrollo)");
            return;
        }
        // Las mismas reglas del login: con otra contraseña no se podría entrar
        if (!validator.validateValue(LoginDto.class, "password", initialPassword).isEmpty()) {
            throw new IllegalStateException("ADMIN_INITIAL_PASSWORD debe tener de 8 a 20 caracteres, "
                    + "con mayúscula, minúscula, número y símbolo, sin espacios");
        }

        admin.setPassword(passwordEncoder.encode(initialPassword));
        userRepository.save(admin);
        log.info("Contraseña inicial del usuario admin reemplazada");
    }
}
