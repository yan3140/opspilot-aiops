package com.opspilot.event.repository;

import com.opspilot.event.entity.OutboxEventEntity;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OutboxEventRepository extends JpaRepository<OutboxEventEntity, Long> {

    /** 多实例发布器用 SKIP LOCKED 并行领取，避免等待同一批事件。 */
    @Query(
        value = """
            select * from outbox_event
            where published_at is null
            order by created_at
            for update skip locked
            limit :limit
            """,
        nativeQuery = true
    )
    List<OutboxEventEntity> claimUnpublished(@Param("limit") int limit);
}
