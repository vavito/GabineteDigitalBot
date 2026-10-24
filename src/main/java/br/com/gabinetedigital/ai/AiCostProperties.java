package br.com.gabinetedigital.ai;

import java.math.BigDecimal;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("app.ai.cost")
public record AiCostProperties(
    @DecimalMin("0.00") @Digits(integer=8,fraction=8) BigDecimal monthlyBudgetUsd,
    @DecimalMin("0.00") @Digits(integer=8,fraction=8) BigDecimal inputUsdPerMillionTokens,
    @DecimalMin("0.00") @Digits(integer=8,fraction=8) BigDecimal outputUsdPerMillionTokens) {
    public AiCostProperties {
        if (monthlyBudgetUsd == null) monthlyBudgetUsd=BigDecimal.ZERO;
        if (inputUsdPerMillionTokens == null) inputUsdPerMillionTokens=new BigDecimal("0.10");
        if (outputUsdPerMillionTokens == null) outputUsdPerMillionTokens=new BigDecimal("0.50");
    }
}
