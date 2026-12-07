import { useEffect, useRef, useState } from "react";
import { toast } from "sonner";
import {
  AlertCircle,
  CalendarDays,
  Download,
  MapPin,
  QrCode,
  RefreshCw,
  Ticket,
} from "lucide-react";

import { Alert, AlertDescription } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import {
  Card,
  CardContent,
  CardFooter,
  CardHeader,
  CardTitle,
} from "@/components/ui/card";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import { ScrollArea } from "@/components/ui/scroll-area";
import { Separator } from "@/components/ui/separator";
import { Skeleton } from "@/components/ui/skeleton";
import { extractApiError, toFriendlyError } from "@/lib/apiError";
import {
  applyPointerTilt,
  gsap,
  prefersReducedMotion,
  resetPointerTilt,
  useGSAP,
} from "@/lib/gsap";
import { useAuth } from "../context/AuthContext";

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

function ticketStatusClass(status: string) {
  switch (status.toUpperCase()) {
    case "ACTIVE":
    case "ISSUED":
      return "border-emerald-500/40 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300";
    case "CHECKED_IN":
    case "USED":
      return "border-indigo-500/40 bg-indigo-500/10 text-indigo-700 dark:text-indigo-300";
    case "CANCELLED":
      return "border-destructive/40 bg-destructive/10 text-destructive";
    default:
      return "border-border bg-muted text-muted-foreground";
  }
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
    throw new Error(await extractApiError(response, "tickets"));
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
  const gridRef = useRef<HTMLDivElement | null>(null);

  useGSAP(
    () => {
      if (prefersReducedMotion() || loading || tickets.length === 0) {
        return;
      }
      gsap.from(".js-ticket-card", {
        y: 16,
        opacity: 0,
        scale: 0.98,
        duration: 0.4,
        stagger: 0.06,
        ease: "power2.out",
        clearProps: "transform,opacity",
      });
    },
    { dependencies: [loading, tickets.length], scope: gridRef },
  );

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
          const msg = toFriendlyError(err, "Could not load your tickets right now.");
          setError(msg);
          toast.error(msg);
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
      const msg = toFriendlyError(err, "Could not refresh your tickets.");
      setError(msg);
      toast.error(msg);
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
        throw new Error(await extractApiError(response, "tickets"));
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
      toast.success(`Downloaded ticket ${ticket.ticketCode}.`);
    } catch (err) {
      const msg = toFriendlyError(err, "Unable to download ticket right now.");
      setError(msg);
      toast.error(msg);
    } finally {
      setDownloadingId(null);
    }
  }

  return (
    <Dialog
      open
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
    >
      <DialogContent className="flex max-h-[90vh] flex-col gap-0 overflow-hidden p-0 sm:max-w-4xl">
        <DialogHeader className="border-b px-6 py-5">
          <span className="text-[11px] font-semibold tracking-widest text-primary uppercase">
            Digital Entry Passes
          </span>
          <DialogTitle id="my-tickets-title" className="text-2xl font-bold">
            My Tickets
          </DialogTitle>
          <DialogDescription>
            {user?.fullName
              ? `${user.fullName} — Present one QR pass per seat at entry`
              : "Present one QR pass per seat at entry"}
          </DialogDescription>
        </DialogHeader>

        <div className="flex flex-wrap items-center justify-between gap-3 border-b bg-muted/30 px-6 py-3">
          <div className="flex flex-wrap items-center gap-2">
            <Badge variant="secondary" className="gap-1.5">
              <QrCode className="size-3.5" />
              {tickets.length} ticket(s)
            </Badge>

            {reservationFilter && (
              <Button
                type="button"
                variant="outline"
                size="xs"
                onClick={() => setReservationFilter(null)}
              >
                Booking {reservationFilter.slice(0, 8)}... · Show all
              </Button>
            )}
          </div>

          <Button
            type="button"
            variant="outline"
            size="sm"
            disabled={refreshing}
            onClick={() => void refreshTickets()}
          >
            <RefreshCw
              className={`size-3.5 ${refreshing ? "animate-spin" : ""}`}
            />
            Refresh
          </Button>
        </div>

        <ScrollArea className="max-h-[65vh] flex-1 px-6 py-4">
          <div className="space-y-4">
            {error && (
              <Alert variant="destructive">
                <AlertCircle className="size-4" />
                <AlertDescription>{error}</AlertDescription>
              </Alert>
            )}

            {loading ? (
              <div className="grid gap-4 sm:grid-cols-2">
                <Skeleton className="h-56 w-full rounded-xl" />
                <Skeleton className="h-56 w-full rounded-xl" />
              </div>
            ) : tickets.length === 0 ? (
              <Card className="border-dashed text-center">
                <CardContent className="flex flex-col items-center gap-2 py-10">
                  <Ticket className="size-9 text-muted-foreground" />
                  <h3 className="font-semibold">No tickets issued yet</h3>
                  <p className="max-w-md text-sm text-muted-foreground">
                    Confirmed seat reservations automatically generate a unique
                    QR ticket for each seat.
                  </p>
                </CardContent>
              </Card>
            ) : (
              <div ref={gridRef} className="grid gap-4 md:grid-cols-2">
                {tickets.map((ticket) => {
                  const qr = qrByTicketId[ticket.ticketId];
                  const seatLabel = `${ticket.rowLabel}${ticket.seatNumber}`;

                  return (
                    <Card
                      key={ticket.ticketId}
                      onMouseMove={(e) =>
                        applyPointerTilt(
                          e.currentTarget,
                          e.clientX,
                          e.clientY,
                          4,
                          -2,
                        )
                      }
                      onMouseLeave={(e) => resetPointerTilt(e.currentTarget)}
                      className="js-ticket-card flex flex-col will-change-transform"
                    >
                      <CardHeader className="pb-2">
                        <div className="flex items-start justify-between gap-2">
                          <div className="space-y-1">
                            <Badge variant="outline" className="text-[10px]">
                              {ticket.eventCategory}
                            </Badge>
                            <CardTitle className="text-base">
                              {ticket.eventTitle}
                            </CardTitle>
                          </div>

                          <Badge
                            variant="outline"
                            className={ticketStatusClass(ticket.status)}
                          >
                            {ticket.status}
                          </Badge>
                        </div>

                        <div className="flex flex-col gap-1 pt-1 text-xs text-muted-foreground">
                          <span className="inline-flex items-center gap-1.5">
                            <CalendarDays className="size-3.5 shrink-0" />
                            {formatDate(ticket.showStartTime)}
                          </span>
                          <span className="inline-flex items-center gap-1.5">
                            <MapPin className="size-3.5 shrink-0" />
                            {ticket.venueName}, {ticket.city}
                          </span>
                        </div>
                      </CardHeader>

                      <CardContent className="flex flex-1 flex-col gap-4 sm:flex-row sm:items-center">
                        <div className="flex size-32 shrink-0 items-center justify-center self-center rounded-xl border bg-white p-2 shadow-xs">
                          {qr ? (
                            <img
                              src={`data:image/svg+xml;utf8,${encodeURIComponent(
                                qr.qrSvg,
                              )}`}
                              alt={`QR code for ticket ${ticket.ticketCode}, seat ${seatLabel}`}
                              className="size-full object-contain"
                            />
                          ) : (
                            <div className="flex flex-col items-center gap-1 text-center text-xs text-slate-500">
                              <QrCode className="size-8" />
                              <span>QR unavailable</span>
                            </div>
                          )}
                        </div>

                        <div className="min-w-0 flex-1 space-y-2 text-xs">
                          <div className="flex items-center justify-between gap-2">
                            <span className="text-muted-foreground">Seat</span>
                            <strong className="text-sm">
                              {seatLabel} · {ticket.seatType}
                            </strong>
                          </div>
                          <Separator />
                          <div className="flex items-center justify-between gap-2">
                            <span className="text-muted-foreground">
                              Ticket Code
                            </span>
                            <code className="truncate font-mono font-semibold">
                              {ticket.ticketCode}
                            </code>
                          </div>
                          <Separator />
                          <div className="flex items-center justify-between gap-2">
                            <span className="text-muted-foreground">Price</span>
                            <strong>{formatPrice(Number(ticket.price))}</strong>
                          </div>
                          <Separator />
                          <div className="flex items-center justify-between gap-2">
                            <span className="text-muted-foreground">
                              Booking Ref
                            </span>
                            <code className="truncate font-mono text-[11px]">
                              {ticket.reservationId.slice(0, 12)}...
                            </code>
                          </div>
                        </div>
                      </CardContent>

                      <CardFooter className="mt-auto flex items-center justify-between gap-2 py-3">
                        <span className="text-[11px] text-muted-foreground">
                          Issued {formatDate(ticket.issuedAt)}
                        </span>

                        <Button
                          type="button"
                          size="sm"
                          disabled={
                            ticket.status === "CANCELLED" ||
                            downloadingId === ticket.ticketId
                          }
                          onClick={() => void downloadTicket(ticket)}
                        >
                          <Download className="size-3.5" />
                          {downloadingId === ticket.ticketId
                            ? "Downloading..."
                            : "Download Ticket"}
                        </Button>
                      </CardFooter>
                    </Card>
                  );
                })}
              </div>
            )}
          </div>
        </ScrollArea>
      </DialogContent>
    </Dialog>
  );
}
