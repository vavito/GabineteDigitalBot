package br.com.gabinetedigital.business;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/businesses")
public class BusinessController {
    private final BusinessService service;
    public BusinessController(BusinessService service) { this.service = service; }
    public record AddAlias(@NotBlank @Size(max=120) String alias) {}
    @PostMapping
    public BusinessView create(@Valid @RequestBody CreateBusiness request) {
        return service.create(request);
    }
    @GetMapping
    public List<BusinessView> list(@RequestParam(defaultValue="0") @Min(0) int page) {
        return service.list(page);
    }
    @PostMapping("/{id}/aliases")
    public BusinessView addAlias(@PathVariable UUID id,@Valid @RequestBody AddAlias request) {
        return service.addAlias(id,request.alias());
    }
    @GetMapping("/resolve")
    public BusinessResolution resolve(@RequestParam @NotBlank @Size(max=120) String reference,
                                      @RequestParam(required=false) FinancialContext financialContext) {
        return service.resolve(reference,financialContext);
    }
}

