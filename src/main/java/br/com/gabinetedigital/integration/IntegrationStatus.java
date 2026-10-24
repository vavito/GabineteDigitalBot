package br.com.gabinetedigital.integration;

/** Resultado uniforme das integrações, distinguindo dados vazios de indisponibilidade. */
public enum IntegrationStatus {
    AVAILABLE,
    DISCONNECTED,
    ERROR
}
