package br.com.gabinetedigital.expense;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/expense-categories")
public class ExpenseCategoryController {
    private final ExpenseCategoryService categories;
    public ExpenseCategoryController(ExpenseCategoryService categories) {this.categories=categories;}
    @GetMapping public ExpenseCategoryService.CategoryPage list(
        @RequestParam(required=false) String cursor,@RequestParam(required=false) Integer limit) {
        return categories.listActive(cursor,limit);
    }
}
