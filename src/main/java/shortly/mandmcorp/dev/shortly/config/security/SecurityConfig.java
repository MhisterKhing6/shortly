
package shortly.mandmcorp.dev.shortly.config.security;


import java.util.Arrays;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import lombok.AllArgsConstructor;

@Configuration
@EnableWebSecurity
@AllArgsConstructor
public class SecurityConfig {

    private final JWTAuthenticationFilter jwtAuthenticationFilter;

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception   {
        http.csrf(customizer -> customizer.disable())
            .cors(cors -> cors.configurationSource(corsConfigurationSource()))
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(
                request -> request.requestMatchers("/api-user/**").permitAll()
                .requestMatchers("/api-company/register", "/api-company/verify-email", "/api-company/resend-verification").permitAll()
                .requestMatchers(org.springframework.http.HttpMethod.POST, "/api-vendor/applications").permitAll()
                .requestMatchers("/health/**", "/error").permitAll()
                .requestMatchers("/swagger-ui/**", "/v3/api-docs/**").permitAll()
                .requestMatchers("/api-tracking/*/track").permitAll()
                .requestMatchers(org.springframework.http.HttpMethod.GET, "/api-storage/public/**").permitAll()
                // Phone/SMS provider notifications (secret in the address) and the contact-centre WebSocket (token in the first frame)
                .requestMatchers("/api-call-center/telephony/hooks/**", "/api-call-center/sms/inbound/**", "/ws/**").permitAll()
                .anyRequest().authenticated()
            )
            // No token: Storage Hub answers 401 so the app sends the user back to sign in. Other paths keep the old 403,
            // which existing clients rely on. (Expired or bad tokens already get 401 from JWTAuthenticationFilter.)
            .exceptionHandling(e -> e.authenticationEntryPoint((request, response, ex) -> {
                String path = request.getRequestURI().substring(request.getContextPath().length());
                if (path.startsWith("/api-storage/")) {
                    response.setStatus(jakarta.servlet.http.HttpServletResponse.SC_UNAUTHORIZED);
                    response.setContentType("application/json");
                    response.setCharacterEncoding("UTF-8");
                    response.getWriter().write("{\"message\":\"Sign in to continue.\",\"data\":null}");
                } else {
                    response.sendError(jakarta.servlet.http.HttpServletResponse.SC_FORBIDDEN, "Access Denied");
                }
            }))
            .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        // "*" already covers the rider Android app (Origin: https://localhost) and a later iPhone build
        // (capacitor://localhost); they are listed so the requirement is visible if "*" is ever narrowed.
        configuration.setAllowedOriginPatterns(Arrays.asList("*", "https://localhost", "capacitor://localhost"));
        configuration.setAllowedMethods(Arrays.asList("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(Arrays.asList("*"));
        configuration.setAllowCredentials(true);
        
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }
}