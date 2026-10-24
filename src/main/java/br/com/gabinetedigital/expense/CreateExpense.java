package br.com.gabinetedigital.expense;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;
public record CreateExpense(
    @NotNull UUID requestId, @NotNull UUID businessId,
    @NotNull @DecimalMin("0.01") @Digits(integer=17, fraction=2) BigDecimal amount,
    @NotNull @Pattern(regexp="BRL") String currency,
    @NotNull LocalDate occurredOn,
    @NotBlank @Size(max=80) String category,
    @NotBlank @Size(max=500) String description,
    @NotBlank @Size(max=120) String payer) {}

