package team.upao.dev.config;

import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import team.upao.dev.auth.repository.ITokenRepository;
import team.upao.dev.filter.JwtAuthenticationFilter;

import java.time.Duration;
import java.util.List;

@Configuration
@EnableWebSecurity // Enable Spring Security
@RequiredArgsConstructor
@EnableMethodSecurity
public class SecurityConfig {
    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final AuthenticationProvider authProvider;
    private final ITokenRepository tokenRepository;
    private final CustomAccessDeniedHandler customAccessDeniedHandler;
    private final CustomAuthenticationEntryPoint customAuthenticationEntryPoint;

    private static final String[] PRODUCT_EDITORS = {"COCINERO", "GERENTE", "ADMINISTRADOR"};

    @Bean
    public SecurityFilterChain authenticationSecurityFilterChain(HttpSecurity http) throws Exception {
        return http
                .cors(Customizer.withDefaults())
                .csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(authRequest ->
                        authRequest
                                .requestMatchers("/ws/**").permitAll()
                                .requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                                .requestMatchers("/auth/check-status").authenticated()
                                .requestMatchers("/auth/private/**").authenticated()
                                .requestMatchers("/auth/login", "/auth/refresh-token").permitAll()
                                .requestMatchers("/auth/register").hasRole("ADMINISTRADOR")
                                .requestMatchers("/swagger-ui/**").permitAll()
                                .requestMatchers("/docs/swagger-config").permitAll()
                                .requestMatchers("/docs/**").permitAll()
                                .requestMatchers("/payments/culqi/webhook").permitAll()
                                .requestMatchers(HttpMethod.POST, "/products/sync-images")
                                    .hasAnyRole("GERENTE", "ADMINISTRADOR")
                                .requestMatchers(HttpMethod.POST, "/products").hasAnyRole(PRODUCT_EDITORS)
                                .requestMatchers(HttpMethod.POST, "/products/*/image").hasAnyRole(PRODUCT_EDITORS)
                                .requestMatchers(HttpMethod.PUT, "/products/*").hasAnyRole(PRODUCT_EDITORS)
                                .requestMatchers(HttpMethod.PATCH, "/products/partial/*").hasAnyRole(PRODUCT_EDITORS)
                                .requestMatchers(HttpMethod.DELETE, "/products/*").hasAnyRole(PRODUCT_EDITORS)
                                .requestMatchers(HttpMethod.GET, "/products-types/**").authenticated()
                                .requestMatchers("/products-types/**").hasAnyRole("GERENTE", "ADMINISTRADOR")
                                .anyRequest().authenticated()
                )
                .exceptionHandling(exception ->
                        exception.accessDeniedHandler(customAccessDeniedHandler)
                                .authenticationEntryPoint(customAuthenticationEntryPoint)
                )
                .sessionManagement(sessionManagement ->
                        sessionManagement
                                .sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .authenticationProvider(authProvider)
                .logout(logout -> {
                    logout.logoutUrl("/auth/logout")
                            .addLogoutHandler((request, response, authentication) -> {
                                String token = request.getHeader(HttpHeaders.AUTHORIZATION);
                                logout(token);
                            })
                            .logoutSuccessHandler((request, response, authentication) -> {
                                response.setStatus(HttpServletResponse.SC_OK);
                                response.getWriter().write("Logout successful");
                                SecurityContextHolder.clearContext();
                            })
                            .logoutSuccessUrl("/auth/login");
                })
                .build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource(
            @Value("${app.cors.allowed-origins}") List<String> allowedOrigins){
        CorsConfiguration configuration= new CorsConfiguration();
        configuration.setAllowedOrigins(allowedOrigins);
        configuration.setAllowedMethods(List.of("GET","POST","PUT","DELETE", "PATCH", "OPTIONS"));
        configuration.setAllowCredentials(true);
        configuration.setAllowedHeaders(List.of(
                "Authorization",
                "Content-Type",
                "ngrok-skip-browser-warning",
                "Access-Control-Allow-Origin",
                "Access-Control-Allow-Credentials",
                "Access-Control-Allow-Headers",
                "Access-Control-Request-Headers",
                "Access-Control-Request-Method"
        ));
        // Sin esto el navegador repite el permiso (OPTIONS) cada 5 segundos y cada petición tarda el doble
        configuration.setMaxAge(Duration.ofHours(2));
        UrlBasedCorsConfigurationSource source= new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**",configuration);
        return source;
    }

    /** Revoca el access token y el refresh token de esta sesión; las demás siguen activas. */
    private void logout(final String header) {
        if (header == null || !header.startsWith("Bearer ")) return;

        tokenRepository.findByToken(header.substring(7))
                .ifPresent(token -> tokenRepository.revokeSession(token.getSessionId()));
    }
}
