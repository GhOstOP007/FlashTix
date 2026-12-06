package com.flashtix.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "tickets")
public class Ticket {

    @Id
    @Column(nullable = false)
    private UUID id;

    @Column(name = "reservation_id", nullable = false)
    private UUID reservationId;

    @Column(name = "show_id", nullable = false)
    private Long showId;

    @Column(name = "show_seat_id", nullable = false)
    private Long showSeatId;

    @Column(name = "user_id", nullable = false)
    private UUID userId;

    @Column(name = "ticket_code", nullable = false, length = 32)
    private String ticketCode;

    @Column(name = "qr_nonce", nullable = false, length = 32)
    private String qrNonce;

    @Column(name = "qr_token_hash", nullable = false, length = 64)
    private String qrTokenHash;

    @Column(nullable = false, length = 20)
    private String status;

    @Column(name = "issued_at", nullable = false)
    private Instant issuedAt;

    @Column(name = "checked_in_at")
    private Instant checkedInAt;

    @Column(name = "checked_in_by")
    private UUID checkedInBy;

    protected Ticket() {
    }

    public UUID getId() {
        return id;
    }

    public UUID getReservationId() {
        return reservationId;
    }

    public Long getShowId() {
        return showId;
    }

    public Long getShowSeatId() {
        return showSeatId;
    }

    public UUID getUserId() {
        return userId;
    }

    public String getTicketCode() {
        return ticketCode;
    }

    public String getQrNonce() {
        return qrNonce;
    }

    public String getQrTokenHash() {
        return qrTokenHash;
    }

    public String getStatus() {
        return status;
    }

    public Instant getIssuedAt() {
        return issuedAt;
    }

    public Instant getCheckedInAt() {
        return checkedInAt;
    }

    public UUID getCheckedInBy() {
        return checkedInBy;
    }
}
