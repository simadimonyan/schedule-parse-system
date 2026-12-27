package app;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.context.annotation.PropertySource;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableAsync
@EnableCaching
@EnableScheduling
@SpringBootApplication
@PropertySource(value = "file:./volumes/runtime/beget.properties", ignoreResourceNotFound = true)
public class App {

    public static void main(String[] args) {
        SpringApplication.run(App.class, args);
    }

}
