package com.bank.transactions.dto;

import java.util.List;
import java.util.function.Function;
import org.springframework.data.domain.Page;

/** Pagina estable para la API (no expone la estructura interna de {@link Page}). */
public record PageResponse<T>(List<T> content, int page, int size, long totalElements, int totalPages) {

    public static <E, T> PageResponse<T> of(Page<E> page, Function<E, T> mapper) {
        return new PageResponse<>(page.getContent().stream().map(mapper).toList(), page.getNumber(),
                page.getSize(), page.getTotalElements(), page.getTotalPages());
    }
}
