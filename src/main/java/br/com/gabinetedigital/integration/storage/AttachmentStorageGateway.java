package br.com.gabinetedigital.integration.storage;

/** Acesso ao armazenamento privado; objetos nunca devem ser publicados por URL pública. */
public interface AttachmentStorageGateway {
    void store(String objectPath, byte[] content, String contentType);
    void delete(String objectPath);
}
