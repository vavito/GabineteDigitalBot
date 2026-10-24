package br.com.gabinetedigital.business;

import java.util.List;

public record BusinessResolution(Status status,List<BusinessView> candidates,boolean truncated) {
    public enum Status { RESOLVED, AMBIGUOUS, NOT_FOUND }
    public String explanation() {
        return switch(status) {
            case RESOLVED -> "Negocio identificado de forma unica.";
            case NOT_FOUND -> "Nao encontrei negocio com essa referencia e contexto. Informe o nome cadastrado ou outro apelido.";
            case AMBIGUOUS -> "Encontrei mais de um negocio para essa referencia: "+candidates.stream()
                .map(b->b.name()+" ("+switch(b.financialContext()) {
                    case BUSINESS -> "negocio"; case OFFICE -> "escritorio"; case PERSONAL -> "pessoal";
                }+")").collect(java.util.stream.Collectors.joining("; "))
                +". Informe qual deles pelo nome completo, contexto ou identificador antes de registrar.";
        };
    }
}
