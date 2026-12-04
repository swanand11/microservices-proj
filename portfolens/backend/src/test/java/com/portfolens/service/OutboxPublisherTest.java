package com.portfolens.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.portfolens.entity.OutboxEvent;
import com.portfolens.repository.OutboxEventRepository;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

@ExtendWith(MockitoExtension.class)
class OutboxPublisherTest {
    @Mock OutboxEventRepository events;
    @Mock RabbitTemplate rabbit;

    @Test
    void keepsEventPendingAndRecordsFailureWhenRabbitSendFails() {
        OutboxEvent event = new OutboxEvent(UUID.randomUUID(), "PortfolioTransactionRecorded",
                "portfolio.transaction.recorded", "{}");
        when(events.findTop50ByPublishedAtIsNullOrderByCreatedAtAsc()).thenReturn(List.of(event));
        doThrow(new AmqpException("broker unavailable")).when(rabbit).convertAndSend(
                eq("portfolens.events"), eq(event.getRoutingKey()), eq(event.getPayload()),
                any(MessagePostProcessor.class), any(CorrelationData.class));

        new OutboxPublisher(events, rabbit, "portfolens.events").publishPending();

        assertNull(event.getPublishedAt());
        assertEquals(1, event.getAttempts());
        assertEquals("broker unavailable", event.getLastError());
        verify(events).save(event);
    }
}
