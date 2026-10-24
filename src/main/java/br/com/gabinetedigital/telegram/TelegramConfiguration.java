package br.com.gabinetedigital.telegram;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import br.com.gabinetedigital.telegram.AttachmentProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({TelegramProperties.class, AttachmentProperties.class})
public class TelegramConfiguration {
}
