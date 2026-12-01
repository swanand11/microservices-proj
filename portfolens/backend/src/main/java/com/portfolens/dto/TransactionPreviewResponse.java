package com.portfolens.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

public record TransactionPreviewResponse(String symbol, LocalDate requestedDate, LocalDate priceDate, BigDecimal referencePrice, BigDecimal estimatedValue, String priceType, String source) {}
