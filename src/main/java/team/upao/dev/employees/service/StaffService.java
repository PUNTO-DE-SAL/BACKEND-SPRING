package team.upao.dev.employees.service;

import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import team.upao.dev.auth.dto.SignupDto;
import team.upao.dev.auth.repository.ITokenRepository;
import team.upao.dev.auth.service.AuthService;
import team.upao.dev.employees.dto.StaffRequestDto;
import team.upao.dev.employees.dto.StaffResponseDto;
import team.upao.dev.employees.model.EmployeeModel;
import team.upao.dev.employees.repository.IEmployeeRepository;
import team.upao.dev.exceptions.DuplicateResourceException;
import team.upao.dev.exceptions.ResourceNotFoundException;
import team.upao.dev.jobs.service.JobService;
import team.upao.dev.persons.repository.IPersonRepository;
import team.upao.dev.users.model.UserModel;
import team.upao.dev.users.repository.IUserRepository;

import java.util.List;

@Service
@RequiredArgsConstructor
public class StaffService {
    private final IEmployeeRepository employeeRepository;
    private final IPersonRepository personRepository;
    private final IUserRepository userRepository;
    private final ITokenRepository tokenRepository;
    private final AuthService authService;
    private final JobService jobService;
    private final PasswordEncoder passwordEncoder;
    private final Validator validator;

    @Transactional(readOnly = true)
    public List<StaffResponseDto> findAll() {
        return employeeRepository.findStaff().stream().map(StaffResponseDto::from).toList();
    }

    @Transactional
    public StaffResponseDto create(StaffRequestDto request) {
        requireValidPassword(request.password());
        if (personRepository.existsByPhone(request.phone())) throw phoneInUse();

        authService.register(SignupDto.builder()
                .name(request.name().strip())
                .lastname(request.lastname().strip())
                .phone(request.phone())
                .username(request.username())
                .email(request.email())
                .password(request.password())
                .jobTitle(request.role().name())
                .build());

        UserModel user = userRepository.findByUsername(request.username()).orElseThrow();
        user.setIsActive(request.active());
        return StaffResponseDto.from(employeeRepository.findFirstByUser_Id(user.getId()).orElseThrow());
    }

    /** Las ventas guardan quién atendió: una cuenta no se borra, se desactiva. */
    @Transactional
    public StaffResponseDto update(Long id, StaffRequestDto request, String currentUsername) {
        EmployeeModel employee = employeeRepository.findById(id)
                .filter(found -> found.getUser() != null)
                .orElseThrow(() -> new ResourceNotFoundException("No existe esa persona en el equipo"));
        UserModel user = employee.getUser();

        boolean changesPassword = request.password() != null && !request.password().isBlank();
        boolean changesAccess = changesPassword
                || !user.getUsername().equals(request.username())
                || user.getRole() != request.role()
                || !user.getIsActive().equals(request.active());

        // También garantiza que siempre quede un administrador activo
        if (changesAccess && user.getUsername().equals(currentUsername)) {
            throw new IllegalStateException(
                    "No puedes cambiar tu propio acceso desde aquí. Tu usuario y contraseña se cambian en Perfil");
        }
        if (changesPassword) requireValidPassword(request.password());
        if (personRepository.existsByPhoneAndIdNot(request.phone(), id)) throw phoneInUse();
        userRepository.findByUsername(request.username())
                .filter(other -> !other.getId().equals(user.getId()))
                .ifPresent(other -> { throw new DuplicateResourceException("Ese nombre de usuario ya está en uso"); });
        userRepository.findByEmail(request.email())
                .filter(other -> !other.getId().equals(user.getId()))
                .ifPresent(other -> { throw new DuplicateResourceException("Ese correo ya está en uso"); });

        employee.setName(request.name().strip());
        employee.setLastname(request.lastname().strip());
        employee.setPhone(request.phone());
        employee.setJob(jobService.findByTitle(request.role().name()));
        user.setUsername(request.username());
        user.setEmail(request.email());
        user.setRole(request.role());
        user.setIsActive(request.active());
        if (changesPassword) user.setPassword(passwordEncoder.encode(request.password()));

        // Sus sesiones abiertas seguirían con el acceso anterior
        if (changesAccess) tokenRepository.revokeOtherSessions(user.getId(), "");
        return StaffResponseDto.from(employee);
    }

    /** Las mismas reglas del login: con otra contraseña no se podría entrar. */
    private void requireValidPassword(String password) {
        if (password == null || !validator.validateValue(SignupDto.class, "password", password).isEmpty()) {
            throw new IllegalArgumentException(
                    "La contraseña debe tener de 8 a 20 caracteres, con mayúscula, minúscula, número y símbolo, sin espacios");
        }
    }

    private static DuplicateResourceException phoneInUse() {
        return new DuplicateResourceException("Ese teléfono ya está registrado");
    }
}
