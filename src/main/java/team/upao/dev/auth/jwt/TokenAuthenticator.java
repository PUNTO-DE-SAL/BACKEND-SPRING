package team.upao.dev.auth.jwt;

import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Component;
import team.upao.dev.auth.enums.TokenType;
import team.upao.dev.auth.model.TokenModel;
import team.upao.dev.auth.repository.ITokenRepository;
import team.upao.dev.users.repository.IUserRepository;

import java.util.Optional;

/** Valida un access token. Lo comparten el filtro HTTP y el canal WebSocket. */
@Component
@RequiredArgsConstructor
public class TokenAuthenticator {
    private static final String BEARER = "Bearer ";

    private final JwtService jwtService;
    private final ITokenRepository tokenRepository;
    private final IUserRepository userRepository;

    /** @return la autenticación, o vacío si el header falta o el token no es utilizable */
    public Optional<UsernamePasswordAuthenticationToken> authenticate(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.startsWith(BEARER)) return Optional.empty();

        String jwt = authorizationHeader.substring(BEARER.length());
        if (!jwtService.isValidToken(jwt) || jwtService.isRefreshToken(jwt)) return Optional.empty();

        Optional<TokenModel> stored = tokenRepository.findByToken(jwt);
        if (stored.isEmpty()
                || stored.get().getTokenType() != TokenType.BEARER
                || stored.get().isRevoked()
                || stored.get().isExpired()) {
            return Optional.empty();
        }

        return userRepository.findByUsername(jwtService.extractUsernameFromToken(jwt))
                .map(UserDetails.class::cast)
                .filter(UserDetails::isEnabled)
                .map(user -> new UsernamePasswordAuthenticationToken(
                        // La sesión viaja como credencial para poder conservarla al cerrar las demás
                        user, stored.get().getSessionId(), user.getAuthorities()));
    }
}
