package com.portfolens.workflow.dto;

import com.portfolens.workflow.dto.StockTransactionSagaRequest.TransactionType;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.UUID;

public record StockTransactionSagaRequest(
        @NotNull UUID portfolioId,
        @NotNull UUID stockId,
        @NotNull TransactionType transactionType,
        @NotNull @jakarta.validation.constraints.DecimalMin("0.00000001") java.math.BigDecimal quantity,
        Instant transactionDate) {
    public enum TransactionType { BUY, SELL }
}
