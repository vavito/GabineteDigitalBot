package br.com.gabinetedigital.business;

import jakarta.validation.constraints.*;
import java.util.UUID;

public record CreateBusiness(@NotNull UUID requestId,@NotBlank @Size(max=120) String name,
                             @NotNull FinancialContext financialContext) {}
