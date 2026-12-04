package com.settlementdesk.legacy;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.ws.wsdl.wsdl11.SimpleWsdl11Definition;
import org.springframework.xml.xsd.SimpleXsdSchema;

@SpringBootApplication
public class LegacyApplication {
    public static void main(String[] args) {
        SpringApplication.run(LegacyApplication.class, args);
    }

    @Bean
    SimpleWsdl11Definition settlement() {
        return new SimpleWsdl11Definition(new ClassPathResource("contracts/settlement.wsdl"));
    }

    @Bean
    SimpleXsdSchema settlementTypes() {
        return new SimpleXsdSchema(new ClassPathResource("contracts/settlement.xsd"));
    }
}
