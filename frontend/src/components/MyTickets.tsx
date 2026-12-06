import { useEffect, useState } from "react";

import {
  CalendarDays,
  Download,
  MapPin,
  QrCode,
  RefreshCw,
  Ticket,
  X,
} from "lucide-react";

import { useAuth } from "../context/AuthContext";
import "./MyTickets.css";

interface TicketItem {
  ticketId: string;
  reservationId: string;
  ticketCode: string;
  status: string;
  issuedAt: string;
  checkedInAt: string | null;
  showId: number;
  showStartTime: string;
  eventId: number;
  eventTitle: string;
  eventCategory: string;
  venueName: string;
  city: string;
  showSeatId: number;
  rowLabel: string;
  seatNumber: number;
  seatType: string;
  price: number;
}

interface TicketQr {
  ticketId: string;
  ticketCode: string;
  status: string;
  qrPayload: string;
  qrSvg: string;
}

interface MyTicketsProps {
  initialReservationId?: string | null;
  onClose: () => void;
}

function formatPrice(price: number) {
  return new Intl.NumberFormat("en-IN", {
    style: "currency",
    currency: "INR",
    maximumFractionDigits: 2,
  }).format(price);
}

function formatDate(value: string) {
  return new Intl.DateTimeFormat("en-IN", {
    dateStyle: "medium",
    timeStyle: "short",
    timeZone: "Asia/Kolkata",
  }).format(new Date(value));
}

async function queryTicketsWithQr(
  accessToken: string,
  reservationFilter: string | null,
): Promise<{ tickets: TicketItem[]; qrMap: Record<string, TicketQr> }> {
  const url = reservationFilter
    ? `/api/tickets?reservationId=${encodeURIComponent(reservationFilter)}`
    : "/api/tickets";

  const response = await fetch(url, {
    headers: {
      Authorization: `Bearer ${accessToken}`,
    },
  });

  if (!response.ok) {
    throw new Error(`Unable to load tickets: HTTP ${response.status}`);
  }

  const data = (await response.json()) as TicketItem[];
  const loaded = Array.isArray(data) ? data : [];

  const qrEntries = await Promise.all(
    loaded
      .filter((t) => t.status !== "CANCELLED")
      .map(async (ticket) => {
        const qrRes = await fetch(
          `/api/tickets/${encodeURIComponent(ticket.ticketId)}/qr`,
          {
            headers: {
              Authorization: `Bearer ${accessToken}`,
            },
          },
        );
        if (!qrRes.ok) {
          return null;
        }
        const qrData = (await qrRes.json()) as TicketQr;
        return [ticket.ticketId, qrData] as const;
      }),
  );

  const qrMap: Record<string, TicketQr> = {};
  for (const entry of qrEntries) {
    if (entry) {
      qrMap[entry[0]] = entry[1];
    }
  }

  return { tickets: loaded, qrMap };
}

export default function MyTickets({
  initialReservationId = null,
  onClose,
}: MyTicketsProps) {
  const { user, accessToken } = useAuth();

  const [reservationFilter, setReservationFilter] = useState<string | null>(
    initialReservationId,
  );
  const [tickets, setTickets] = useState<TicketItem[]>([]);
  const [qrByTicketId, setQrByTicketId] = useState<Record<string, TicketQr>>(
    {},
  );
  const [loading, setLoading] = useState(true);
  const [refreshing, setRefreshing] = useState(false);
  const [downloadingId, setDownloadingId] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (!accessToken) {
      return;
    }

    let active = true;

    async function load() {
      try {
        const result = await queryTicketsWithQr(accessToken!, reservationFilter);
        if (active) {
          setTickets(result.tickets);
          setQrByTicketId(result.qrMap);
          setError(null);
        }
      } catch (err) {
        if (active) {
          setError(
            err instanceof Error ? err.message : "Could not load your tickets.",
          );
        }
      } finally {
        if (active) {
          setLoading(false);
          setRefreshing(false);
        }
      }
    }

    void load();

    return () => {
      active = false;
    };
  }, [accessToken, reservationFilter]);

  async function refreshTickets() {
    if (!accessToken) {
      return;
    }
    setError(null);
    setRefreshing(true);
    try {
      const result = await queryTicketsWithQr(accessToken, reservationFilter);
      setTickets(result.tickets);
      setQrByTicketId(result.qrMap);
    } catch (err) {
      setError(
        err instanceof Error ? err.message : "Could not load your tickets.",
      );
    } finally {
      setRefreshing(false);
    }
  }

  async function downloadTicket(ticket: TicketItem) {
    if (!accessToken) {
      return;
    }

    setDownloadingId(ticket.ticketId);
    setError(null);

    try {
      const response = await fetch(
        `/api/tickets/${encodeURIComponent(ticket.ticketId)}/download`,
        {
          headers: {
            Authorization: `Bearer ${accessToken}`,
          },
        },
      );

      if (!response.ok) {
        throw new Error(`Download failed: HTTP ${response.status}`);
      }

      const blob = await response.blob();
      const objectUrl = URL.createObjectURL(blob);
      const link = document.createElement("a");
      link.href = objectUrl;
      link.download = `flashtix-ticket-${ticket.ticketCode}.html`;
      document.body.appendChild(link);
      link.click();
      link.remove();
      URL.revokeObjectURL(objectUrl);
    } catch (err) {
      setError(
        err instanceof Error ? err.message : "Unable to download ticket.",
      );
    } finally {
      setDownloadingId(null);
    }
  }

  return (
    <div className="my-tickets-backdrop" onClick={onClose}>
      <section
        className="my-tickets-modal"
        role="dialog"
        aria-modal="true"
        aria-labelledby="my-tickets-title"
        onClick={(e) => {
          e.stopPropagation();
        }}
      >
        <header className="my-tickets-header">
          <div>
            <span className="my-tickets-eyebrow">DIGITAL ENTRY PASSES</span>
            <h2 id="my-tickets-title">My Tickets</h2>
            <p>
              {user?.fullName
                ? `${user.fullName} — Present one QR pass per seat at entry`
                : "Present one QR pass per seat at entry"}
            </p>
          </div>

          <button
            type="button"
            className="my-tickets-close"
            onClick={onClose}
            aria-label="Close tickets"
          >
            <X size={21} />
          </button>
        </header>

        <div className="my-tickets-toolbar">
          <div className="my-tickets-summary">
            <span>
              <QrCode size={16} />
              {tickets.length} ticket(s)
            </span>

            {reservationFilter && (
              <button
                type="button"
                className="my-tickets-filter-clear"
                onClick={() => setReservationFilter(null)}
              >
                Showing booking {reservationFilter.slice(0, 8)}... · Show all
              </button>
            )}
          </div>

          <button
            type="button"
            className="my-tickets-refresh"
            disabled={refreshing}
            onClick={() => void refreshTickets()}
          >
            <RefreshCw size={16} />
            Refresh
          </button>
        </div>

        {error && (
          <div className="my-tickets-error" role="alert">
            {error}
          </div>
        )}

        {loading ? (
          <div className="my-tickets-empty">Loading your tickets...</div>
        ) : tickets.length === 0 ? (
          <div className="my-tickets-empty">
            <Ticket size={38} />
            <h3>No tickets issued yet</h3>
            <p>
              Confirmed seat reservations automatically generate a unique QR
              ticket for each seat.
            </p>
          </div>
        ) : (
          <div className="my-tickets-grid">
            {tickets.map((ticket) => {
              const qr = qrByTicketId[ticket.ticketId];
              const seatLabel = `${ticket.rowLabel}${ticket.seatNumber}`;

              return (
                <article className="my-ticket-card" key={ticket.ticketId}>
                  <div className="my-ticket-top">
                    <div>
                      <span className="my-ticket-category">
                        {ticket.eventCategory}
                      </span>
                      <h3>{ticket.eventTitle}</h3>
                    </div>

                    <span
                      className={`my-ticket-status ${ticket.status.toLowerCase()}`}
                    >
                      {ticket.status}
                    </span>
                  </div>

                  <div className="my-ticket-meta">
                    <span>
                      <CalendarDays size={15} />
                      {formatDate(ticket.showStartTime)}
                    </span>
                    <span>
                      <MapPin size={15} />
                      {ticket.venueName}, {ticket.city}
                    </span>
                  </div>

                  <div className="my-ticket-body">
                    <div className="my-ticket-qr-box">
                      {qr ? (
                        <img
                          src={`data:image/svg+xml;utf8,${encodeURIComponent(
                            qr.qrSvg,
                          )}`}
                          alt={`QR code for ticket ${ticket.ticketCode}, seat ${seatLabel}`}
                          className="my-ticket-qr-img"
                        />
                      ) : (
                        <div className="my-ticket-qr-placeholder">
                          <QrCode size={42} />
                          <span>QR unavailable</span>
                        </div>
                      )}
                    </div>

                    <div className="my-ticket-details">
                      <div className="my-ticket-detail-row">
                        <span>Seat</span>
                        <strong>
                          {seatLabel} · {ticket.seatType}
                        </strong>
                      </div>
                      <div className="my-ticket-detail-row">
                        <span>Ticket Code</span>
                        <code>{ticket.ticketCode}</code>
                      </div>
                      <div className="my-ticket-detail-row">
                        <span>Price</span>
                        <strong>{formatPrice(Number(ticket.price))}</strong>
                      </div>
                      <div className="my-ticket-detail-row">
                        <span>Booking Ref</span>
                        <code>{ticket.reservationId}</code>
                      </div>
                    </div>
                  </div>

                  <div className="my-ticket-footer">
                    <span className="my-ticket-issued">
                      Issued {formatDate(ticket.issuedAt)}
                    </span>

                    <button
                      type="button"
                      className="my-ticket-download"
                      disabled={
                        ticket.status === "CANCELLED" ||
                        downloadingId === ticket.ticketId
                      }
                      onClick={() => void downloadTicket(ticket)}
                    >
                      <Download size={16} />
                      {downloadingId === ticket.ticketId
                        ? "Downloading..."
                        : "Download Ticket"}
                    </button>
                  </div>
                </article>
              );
            })}
          </div>
        )}
      </section>
    </div>
  );
}
