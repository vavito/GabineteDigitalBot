package br.com.gabinetedigital.ai;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
public interface AssistantRequestRepository extends JpaRepository<AssistantRequest,UUID> {}
