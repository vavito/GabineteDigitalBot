package br.com.gabinetedigital.conversation;

public class ConversationBusyException extends IllegalStateException {
    public ConversationBusyException() {
        super("Esta conversa possui uma mensagem em processamento. Aguarde a conclusao antes de enviar outra.");
    }
}
