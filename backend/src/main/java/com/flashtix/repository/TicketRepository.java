package com.flashtix.repository;

import com.flashtix.entity.Ticket;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface TicketRepository extends JpaRepository<Ticket, UUID> {

    List<Ticket> findByUserIdOrderByIssuedAtDesc(UUID userId);

    List<Ticket> findByReservationIdAndUserIdOrderByShowSeatIdAsc(UUID reservationId, UUID userId);

    Optional<Ticket> findByIdAndUserId(UUID id, UUID userId);

    Optional<Ticket> findByTicketCode(String ticketCode);
}
