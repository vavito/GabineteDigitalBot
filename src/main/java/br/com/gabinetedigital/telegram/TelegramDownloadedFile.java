package br.com.gabinetedigital.telegram;

record TelegramDownloadedFile(byte[] content) {
    TelegramDownloadedFile {
        if (content == null || content.length == 0) throw new IllegalArgumentException("Arquivo vazio.");
        content = content.clone();
    }

    @Override
    public byte[] content() {
        return content.clone();
    }
}
