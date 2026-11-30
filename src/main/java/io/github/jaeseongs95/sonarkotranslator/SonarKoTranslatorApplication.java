package io.github.jaeseongs95.sonarkotranslator;

import io.github.jaeseongs95.sonarkotranslator.config.L10nAppProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(L10nAppProperties.class)
public class SonarKoTranslatorApplication {

    public static void main(String[] args) {
        if (isCliInvocation(args)) {
            var ctx = new SpringApplicationBuilder(SonarKoTranslatorApplication.class)
                    .web(WebApplicationType.NONE)
                    .properties("spring.main.banner-mode=off")
                    .run(args);
            System.exit(SpringApplication.exit(ctx, () -> 0));
            return;
        }
        SpringApplication.run(SonarKoTranslatorApplication.class, args);
    }

    static boolean isCliInvocation(String[] args) {
        return args != null && args.length > 0 && args[0] != null && !args[0].isBlank() && !args[0].startsWith("-");
    }
}
