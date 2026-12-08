package dev.smartparking.backend;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
class BookingSecurity {
    @Bean
    SecurityFilterChain bookingApi(HttpSecurity http, @Value("${auth.service.url}") String authUrl)
            throws Exception {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        var factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(Duration.ofSeconds(5));
        var auth = RestClient.builder().baseUrl(authUrl).requestFactory(factory).build();
        return http.csrf(csrf -> csrf.disable())
                .sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(routes -> routes.requestMatchers("/actuator/health", "/error").permitAll()
                        .requestMatchers("/api/bookings/**").authenticated().anyRequest().denyAll())
                .addFilterBefore(new SessionFilter(auth), UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    private record AuthIdentity(boolean active, long userId, String name) {}

    private static final class SessionFilter extends OncePerRequestFilter {
        private final RestClient auth;

        SessionFilter(RestClient auth) {
            this.auth = auth;
        }

        @Override
        protected boolean shouldNotFilter(HttpServletRequest request) {
            return !request.getRequestURI().startsWith(request.getContextPath() + "/api/bookings");
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws IOException, ServletException {
            String header = request.getHeader(HttpHeaders.AUTHORIZATION);
            if (header == null || !header.startsWith("Bearer ") || header.substring(7).isBlank()) {
                response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
                return;
            }
            AuthIdentity identity;
            try {
                identity = auth.get().uri("/api/auth/introspect").header(HttpHeaders.AUTHORIZATION, header)
                        .retrieve().body(AuthIdentity.class);
            } catch (HttpClientErrorException.Unauthorized ex) {
                response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
                return;
            } catch (RestClientException ex) {
                response.sendError(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
                return;
            }
            if (identity == null || !identity.active() || identity.userId() < 1) {
                response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
                return;
            }
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(
                    identity.userId(), null, AuthorityUtils.NO_AUTHORITIES));
            SecurityContextHolder.setContext(context);
            chain.doFilter(request, response);
        }
    }
}
