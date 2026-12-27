package app.configuration;

import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.parameters.QueryParameter;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Locale;
import java.util.regex.Pattern;

@Slf4j
@Configuration(proxyBeanMethods = false)
public class ApiClientConfiguration implements WebMvcConfigurer {
    private static final String PREFIX = "/api/v1/";
    private static final String PARAM = "client";
    private static final Pattern FORMAT = Pattern.compile(
            "(android|ios|web)/([0-9]{1,9}(?:\\.[0-9]{1,9}){1,3})", Pattern.CASE_INSENSITIVE);

    /** Self-reported diagnostics only. Never use this value for access decisions. */
    public record ClientInfo(String platform, String version) {}
    public static final String ATTRIBUTE = ClientInfo.class.getName();

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                if (request.getDispatcherType() != DispatcherType.REQUEST || !(handler instanceof HandlerMethod)) {
                    return true;
                }
                String[] values = request.getParameterValues(PARAM);
                if (values == null || values.length != 1 || values[0] == null) return true;
                var match = FORMAT.matcher(values[0]);
                if (match.matches()) {
                    var client = new ClientInfo(match.group(1).toLowerCase(Locale.ROOT), match.group(2));
                    request.setAttribute(ATTRIBUTE, client);
                    log.atInfo().addKeyValue("platform", client.platform()).addKeyValue("appVersion", client.version())
                            .log("API client {} {}", request.getMethod(),
                                    request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE));
                }
                return true;
            }
        }).addPathPatterns(PREFIX + "**");
    }

    @Bean
    OpenApiCustomizer apiClientParameter() {
        return api -> {
            if (api.getPaths() == null) return;
            api.getPaths().forEach((path, item) -> {
                if (!path.startsWith(PREFIX)) return;
                item.readOperations().forEach(operation -> {
                    if (operation.getParameters() != null && operation.getParameters().stream()
                            .anyMatch(p -> "query".equals(p.getIn()) && PARAM.equals(p.getName()))) return;
                    operation.addParametersItem(new QueryParameter().name(PARAM).required(false)
                            .schema(new StringSchema()).example("ios/1.5.2")
                            .description("Платформа и версия для диагностики, например android/1.6, ios/1.5.2 или web/2.0. "
                                    + "При отсутствии или неверном формате параметр игнорируется."));
                });
            });
        };
    }
}
