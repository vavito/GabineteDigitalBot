package br.com.gabinetedigital.business;

import java.util.List;
import java.util.UUID;

public record BusinessView(UUID id,String name,FinancialContext financialContext,List<String> aliases) {}
