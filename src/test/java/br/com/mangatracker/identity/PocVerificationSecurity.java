package br.com.mangatracker.identity;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
@Profile("poc-verification")
class PocVerificationSecurity {
    @Bean
    @Order(0)
    SecurityFilterChain legacyContracts(HttpSecurity http) throws Exception {
        return http.securityMatcher("/api/mangas", "/api/mangas/**", "/api/providers/**", "/actuator", "/actuator/**")
                .csrf(csrf -> csrf.disable())
                .authorizeHttpRequests(routes -> routes.anyRequest().permitAll()).build();
    }
}
