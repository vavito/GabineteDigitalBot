package br.com.gabinetedigital.conversation;

import java.util.*;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ConversationMessageRepository extends JpaRepository<ConversationMessage,UUID> {
    List<ConversationMessage> findByConversationIdAndTurnIndexLessThanOrderByTurnIndexDescRoleAsc(
        UUID conversationId,long turnIndex,Pageable pageable);
    long countByConversationId(UUID conversationId);
}
