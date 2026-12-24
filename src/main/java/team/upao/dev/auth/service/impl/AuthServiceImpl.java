package team.upao.dev.auth.service.impl;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import team.upao.dev.auth.dto.*;
import team.upao.dev.auth.enums.TokenType;
import team.upao.dev.auth.model.TokenModel;
import team.upao.dev.auth.repository.ITokenRepository;
import team.upao.dev.auth.service.AuthService;
import team.upao.dev.auth.jwt.JwtService;
import team.upao.dev.employees.dto.EmployeeRequestDto;
import team.upao.dev.employees.service.EmployeeService;
import team.upao.dev.exceptions.DuplicateResourceException;
import team.upao.dev.exceptions.ResourceNotFoundException;
import team.upao.dev.jobs.enums.JobEnum;
import team.upao.dev.jobs.model.JobModel;
import team.upao.dev.jobs.service.impl.JobServiceImpl;
import team.upao.dev.persons.dto.PersonByFullName;
import team.upao.dev.users.dto.UserDto;
import team.upao.dev.users.dto.UserResponseDto;
import team.upao.dev.users.enums.UserRole;
import team.upao.dev.users.mapper.IUserMapper;
import team.upao.dev.users.model.UserModel;
import team.upao.dev.users.service.UserService;

import java.time.Instant;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuthServiceImpl implements AuthService {
    private final UserService userService;
    private final IUserMapper userMapper;
    private final EmployeeService employeeService;
    private final JobServiceImpl jobService;
    private final JwtService jwtService;
    private final PasswordEncoder passwordEncoder;
    private final ITokenRepository tokenRepository;
    private final AuthenticationManager authenticationManager;

    @Override
    @Transactional
    public AuthResponseDto login(final LoginDto request) {
        try {
            Authentication authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(
                            request.getUsername(),
                            request.getPassword()
                    )
            );

            UserModel userModel = this.userService.findModelByUsername(request.getUsername());

            SecurityContextHolder.getContext().setAuthentication(authentication);
            userModel.setLastLogin(Instant.now());
            TokensResponseDto tokens = jwtService.generateToken(authentication);

            // Cada login es una sesión propia: no cierra las de otros equipos
            String sessionId = UUID.randomUUID().toString();
            tokenRepository.deleteExpired(userModel.getId(), Instant.now());
            saveToken(userModel, tokens.accessToken(), TokenType.BEARER, sessionId);
            saveToken(userModel, tokens.refreshToken(), TokenType.REFRESH, sessionId);

            UserResponseDto user = buildUserResponseDto(userModel);

            return new AuthResponseDto(user, tokens);
        } catch (RuntimeException e) {
            log.error("Error during login: {}", e.getMessage());
            throw new IllegalArgumentException("Usuario o contraseña incorrectos");
        }
    }

    private UserResponseDto buildUserResponseDto(UserModel userModel) {
        JobEnum jobTitle = null;
        if (userModel.getEmployees() != null && !userModel.getEmployees().isEmpty()) {
            EmployeeRequestDto employee = employeeService.findById(userModel.getEmployees().get(0).getId());
            if (employee != null) {
                jobTitle = employee.getJobName();
            }
        }
        PersonByFullName person = userService.findByUsernameWithFullName(userModel.getUsername());
        return userMapper.toDtoWithFullNameAndJobTitle(userModel, person.name(), person.lastname(), jobTitle);
    }

    @Transactional
    @Override
    public void register(final SignupDto request) {
        if (this.userService.existsByUsername(request.getUsername())) {
            throw new DuplicateResourceException("Ese nombre de usuario ya está en uso");
        }

        if (this.userService.existsByEmail(request.getEmail())) {
            throw new DuplicateResourceException("Ese correo ya está en uso");
        }

        JobModel job = jobService.findByTitle(request.getJobTitle());
        UserRole userRole = switch (job.getTitle()) {
            case GERENTE       -> UserRole.GERENTE;
            case CAJERO        -> UserRole.CAJERO;
            case COCINERO      -> UserRole.COCINERO;
            case ADMINISTRADOR -> UserRole.ADMINISTRADOR;
            default            -> UserRole.MESERO;
        };

        UserModel user = UserModel.builder()
                .username(request.getUsername())
                .password(passwordEncoder.encode(request.getPassword()))
                .email(request.getEmail())
                .role(userRole)
                .isActive(true)
                .build();

        this.userService.create(user);

        log.info("Creating user with username: {}", user.getUsername());

        Double salary = jobService.getSalaryByJobTitle(job);

        EmployeeRequestDto employeeDto = EmployeeRequestDto.builder()
                .name(request.getName())
                .lastname(request.getLastname())
                .phone(request.getPhone())
                .salary(salary)
                .jobId(job.getId())
                .userId(user.getId())
                .build();

        this.employeeService.create(employeeDto);
    }

    @Override
    @Transactional
    public AuthResponseDto checkAuthStatus(UserDto userDto, String accessToken) {
        UserModel userModel = userService.findModelByUsername(userDto.getUsername());
        if (userModel == null || !userModel.getIsActive()) {
            throw new ResourceNotFoundException("User is not active or does not exist");
        }

        UsernamePasswordAuthenticationToken auth =
                new UsernamePasswordAuthenticationToken(
                        userModel,
                        null,
                        userModel.getAuthorities()
                );

        UserResponseDto user = buildUserResponseDto(userModel);

        TokensResponseDto tokens = TokensResponseDto.builder()
                .accessToken(accessToken)
                .refreshToken("")
                .build();

        return new AuthResponseDto(user, tokens);
    }

    private void saveToken(UserModel user, String jwt, TokenType type, String sessionId) {
        tokenRepository.save(TokenModel.builder()
                .user(user)
                .token(jwt)
                .tokenType(type)
                .sessionId(sessionId)
                .expiresAt(jwtService.getExpiration(jwt).toInstant())
                .build());
    }

    @Override
    @Transactional
    public TokensResponseDto refreshToken(@Valid RefreshTokenRequestDto token) {
        String refreshToken = token.getRefreshToken();

        TokenModel stored = jwtService.isRefreshToken(refreshToken)
                ? tokenRepository.findByToken(refreshToken).orElse(null)
                : null;
        if (stored == null || stored.isRevoked() || stored.isExpired() || !stored.getUser().isEnabled()) {
            throw new BadCredentialsException("Sesión no válida o expirada");
        }

        UserModel user = stored.getUser();
        String accessToken = jwtService.generateAccessToken(
                new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities()));

        // El access token anterior no se revoca: vence solo en minutos y puede haber
        // peticiones en curso (u otra pestaña) que todavía lo usan.
        tokenRepository.deleteExpired(user.getId(), Instant.now());
        saveToken(user, accessToken, TokenType.BEARER, stored.getSessionId());
        return new TokensResponseDto(accessToken, refreshToken);
    }
}
