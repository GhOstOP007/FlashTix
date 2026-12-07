import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  AlertCircle,
  CalendarDays,
  CheckCircle2,
  Clock3,
  MapPin,
  QrCode,
  RefreshCw,
  Ticket,
  XCircle,
} from "lucide-react";

import { Alert, AlertDescription } from "@/components/ui/alert";
import {
  AlertDialog,
  AlertDialogAction,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogHeader,
  AlertDialogTitle,
} from "@/components/ui/alert-dialog";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardFooter, CardHeader, CardTitle } from "@/components/ui/card";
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
import { Tabs, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { gsap, prefersReducedMotion, useGSAP } from "@/lib/gsap";
import { useAuth } from "../context/AuthContext";

type BookingStatus = "HELD" | "CONFIRMED" | "CANCELLED" | "EXPIRED";
type BookingFilter = "ALL" | "HELD" | "CONFIRMED" | "CANCELLED" | "EXPIRED";

interface Reservation {
  reservationId: string;
  showId: number;
  showSeatIds: number[];
  status: string;
  totalPrice: number;
  expiresAt: string;
  createdAt: string;
}

interface ShowDetails {
  id: number;
  eventId: number;
  venueId: number;
  startTime: string;
  status: string;
}

interface EventDetails {
  id: number;
  title: string;
  venueName: string;
  city: string;
}

interface SeatDetails {
  id: number;
  rowLabel: string;
  seatNumber: number;
}

interface BookingInfo {
  eventTitle: string;
  venue: string;
  showTime: string | null;
  seatLabels: Record<number, string>;
}

interface MyBookingsProps {
  onClose: () => void;
  onViewTickets?: (reservationId: string) => void;
}

const FILTERS: BookingFilter[] = [
  "ALL",
  "HELD",
  "CONFIRMED",
  "CANCELLED",
  "EXPIRED",
];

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

function formatCountdown(milliseconds: number) {
  const seconds = Math.max(0, Math.ceil(milliseconds / 1000));
  const minutes = Math.floor(seconds / 60);
  const remainder = seconds % 60;
  return `${String(minutes).padStart(2, "0")}:${String(remainder).padStart(
    2,
    "0",
  )}`;
}

function effectiveStatus(reservation: Reservation, now: number): BookingStatus {
  if (
    reservation.status === "HELD" &&
    Date.parse(reservation.expiresAt) <= now
  ) {
    return "EXPIRED";
  }
  return reservation.status as BookingStatus;
}

function statusBadgeClasses(status: BookingStatus): string {
  switch (status) {
    case "CONFIRMED":
      return "border-emerald-500/40 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300";
    case "HELD":
      return "border-amber-500/40 bg-amber-500/10 text-amber-700 dark:text-amber-300";
    case "CANCELLED":
      return "border-destructive/40 bg-destructive/10 text-destructive";
    default:
      return "border-border bg-muted text-muted-foreground";
  }
}

async function getError(response: Response) {
  try {
    const body = await response.json();
    if (typeof body.detail === "string") {
      return body.detail;
    }
    if (typeof body.message === "string") {
      return body.message;
    }
  } catch {
    // Use HTTP status if the body is unavailable.
  }
  return `Request failed (HTTP ${response.status})`;
}

export default function MyBookings({
  onClose,
  onViewTickets,
}: MyBookingsProps) {
  const { user, accessToken, isAuthenticated, logout } = useAuth();

  const [bookings, setBookings] = useState<Reservation[]>([]);
  const [bookingInfo, setBookingInfo] = useState<Record<number, BookingInfo>>(
    {},
  );
  const [filter, setFilter] = useState<BookingFilter>("ALL");
  const [loading, setLoading] = useState(true);
  const [refreshing, setRefreshing] = useState(false);
  const [cancellingId, setCancellingId] = useState<string | null>(null);
  const [pendingCancelId, setPendingCancelId] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  const [now, setNow] = useState(() => Date.now());
  const listRef = useRef<HTMLDivElement | null>(null);

  const loadBookings = useCallback(
    async (signal?: AbortSignal) => {
      if (!accessToken) return;

      setRefreshing(true);
      setError(null);

      try {
        const response = await fetch("/api/reservations", {
          headers: {
            Authorization: `Bearer ${accessToken}`,
          },
          signal,
        });

        if (response.status === 401) {
          logout();
          throw new Error("Your session has expired. Please log in again.");
        }

        if (!response.ok) {
          throw new Error(await getError(response));
        }

        const data: Reservation[] = await response.json();

        if (signal?.aborted) return;

        setBookings(
          [...data].sort(
            (a, b) => Date.parse(b.createdAt) - Date.parse(a.createdAt),
          ),
        );

        const showIds = [...new Set(data.map((booking) => booking.showId))];

        const details = await Promise.all(
          showIds.map(async (showId) => {
            const fallback: BookingInfo = {
              eventTitle: `Show #${showId}`,
              venue: "Venue details unavailable",
              showTime: null,
              seatLabels: {},
            };

            try {
              const [showResponse, seatsResponse] = await Promise.all([
                fetch(`/api/shows/${showId}`, { signal }),
                fetch(`/api/shows/${showId}/seats`, { signal }),
              ]);

              if (!showResponse.ok) {
                return [showId, fallback] as const;
              }

              const show: ShowDetails = await showResponse.json();
              const info: BookingInfo = {
                ...fallback,
                showTime: show.startTime,
              };

              if (seatsResponse.ok) {
                const seats: SeatDetails[] = await seatsResponse.json();
                info.seatLabels = Object.fromEntries(
                  seats.map((seat) => [
                    seat.id,
                    `${seat.rowLabel}${seat.seatNumber}`,
                  ]),
                );
              }

              const eventResponse = await fetch(`/api/events/${show.eventId}`, {
                signal,
              });

              if (eventResponse.ok) {
                const event: EventDetails = await eventResponse.json();
                info.eventTitle = event.title;
                info.venue = `${event.venueName}, ${event.city}`;
              }

              return [showId, info] as const;
            } catch {
              return [showId, fallback] as const;
            }
          }),
        );

        if (signal?.aborted) return;
        setBookingInfo(Object.fromEntries(details));
      } catch (err) {
        if (signal?.aborted) return;
        setError(
          err instanceof Error ? err.message : "Unable to load bookings.",
        );
      } finally {
        if (!signal?.aborted) {
          setLoading(false);
          setRefreshing(false);
        }
      }
    },
    [accessToken, logout],
  );

  useEffect(() => {
    const controller = new AbortController();

    async function fetchInitial() {
      if (!isAuthenticated || !accessToken) {
        return;
      }
      try {
        const response = await fetch("/api/reservations", {
          headers: {
            Authorization: `Bearer ${accessToken}`,
          },
          signal: controller.signal,
        });

        if (response.status === 401) {
          logout();
          throw new Error("Your session has expired. Please log in again.");
        }

        if (!response.ok) {
          throw new Error(await getError(response));
        }

        const data: Reservation[] = await response.json();
        if (controller.signal.aborted) return;

        setBookings(
          [...data].sort(
            (a, b) => Date.parse(b.createdAt) - Date.parse(a.createdAt),
          ),
        );

        const showIds = [...new Set(data.map((booking) => booking.showId))];

        const details = await Promise.all(
          showIds.map(async (showId) => {
            const fallback: BookingInfo = {
              eventTitle: `Show #${showId}`,
              venue: "Venue details unavailable",
              showTime: null,
              seatLabels: {},
            };

            try {
              const [showResponse, seatsResponse] = await Promise.all([
                fetch(`/api/shows/${showId}`, { signal: controller.signal }),
                fetch(`/api/shows/${showId}/seats`, {
                  signal: controller.signal,
                }),
              ]);

              if (!showResponse.ok) {
                return [showId, fallback] as const;
              }

              const show: ShowDetails = await showResponse.json();
              const info: BookingInfo = {
                ...fallback,
                showTime: show.startTime,
              };

              if (seatsResponse.ok) {
                const seats: SeatDetails[] = await seatsResponse.json();
                info.seatLabels = Object.fromEntries(
                  seats.map((seat) => [
                    seat.id,
                    `${seat.rowLabel}${seat.seatNumber}`,
                  ]),
                );
              }

              const eventResponse = await fetch(`/api/events/${show.eventId}`, {
                signal: controller.signal,
              });

              if (eventResponse.ok) {
                const event: EventDetails = await eventResponse.json();
                info.eventTitle = event.title;
                info.venue = `${event.venueName}, ${event.city}`;
              }

              return [showId, info] as const;
            } catch {
              return [showId, fallback] as const;
            }
          }),
        );

        if (controller.signal.aborted) return;
        setBookingInfo(Object.fromEntries(details));
      } catch (err) {
        if (controller.signal.aborted) return;
        setError(
          err instanceof Error ? err.message : "Unable to load bookings.",
        );
      } finally {
        if (!controller.signal.aborted) {
          setLoading(false);
          setRefreshing(false);
        }
      }
    }

    void fetchInitial();
    return () => controller.abort();
  }, [isAuthenticated, accessToken, logout]);

  useEffect(() => {
    const interval = window.setInterval(() => {
      setNow(Date.now());
    }, 1000);

    return () => window.clearInterval(interval);
  }, []);

  const filteredBookings = useMemo(() => {
    return bookings.filter((booking) => {
      if (filter === "ALL") return true;
      return effectiveStatus(booking, now) === filter;
    });
  }, [bookings, filter, now]);

  const activeCount = useMemo(
    () =>
      bookings.filter((booking) => effectiveStatus(booking, now) === "HELD")
        .length,
    [bookings, now],
  );

  useGSAP(
    () => {
      if (prefersReducedMotion() || loading || filteredBookings.length === 0) {
        return;
      }
      gsap.from(".js-booking-card", {
        y: 14,
        opacity: 0,
        duration: 0.35,
        stagger: 0.05,
        ease: "power2.out",
        clearProps: "transform,opacity",
      });
    },
    { dependencies: [loading, filter, filteredBookings.length], scope: listRef },
  );

  async function confirmCancelBooking(reservationId: string) {
    if (!accessToken || cancellingId) return;

    setPendingCancelId(null);
    setCancellingId(reservationId);
    setError(null);
    setMessage(null);

    try {
      const response = await fetch(
        `/api/reservations/${reservationId}/cancel`,
        {
          method: "POST",
          headers: {
            Authorization: `Bearer ${accessToken}`,
          },
        },
      );

      if (response.status === 401) {
        logout();
        throw new Error("Your session has expired. Please log in again.");
      }

      if (!response.ok) {
        throw new Error(await getError(response));
      }

      const updated: Reservation = await response.json();

      setBookings((previous) =>
        previous.map((booking) =>
          booking.reservationId === updated.reservationId ? updated : booking,
        ),
      );

      setMessage("Reservation cancelled. Your seats have been released.");
      await loadBookings();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Cancellation failed.");
    } finally {
      setCancellingId(null);
    }
  }

  return (
    <>
      <Dialog
        open
        onOpenChange={(open) => {
          if (!open) onClose();
        }}
      >
        <DialogContent className="flex max-h-[90vh] flex-col gap-0 overflow-hidden p-0 sm:max-w-3xl">
          <DialogHeader className="border-b px-6 py-5">
            <span className="text-[11px] font-semibold tracking-widest text-primary uppercase">
              Your Experiences
            </span>
            <DialogTitle id="my-bookings-title" className="text-2xl font-bold">
              My Bookings
            </DialogTitle>
            <DialogDescription>
              {user?.fullName
                ? `Welcome, ${user.fullName}`
                : "Manage your reservations"}
            </DialogDescription>
          </DialogHeader>

          <div className="flex flex-wrap items-center justify-between gap-3 border-b bg-muted/30 px-6 py-3">
            <div className="flex flex-wrap items-center gap-2">
              <Badge variant="secondary" className="gap-1.5">
                <Ticket className="size-3.5" />
                {bookings.length} total
              </Badge>
              <Badge variant="outline" className="gap-1.5">
                <Clock3 className="size-3.5" />
                {activeCount} active
              </Badge>
            </div>

            <Button
              type="button"
              variant="outline"
              size="sm"
              disabled={refreshing}
              onClick={() => void loadBookings()}
            >
              <RefreshCw
                className={`size-3.5 ${refreshing ? "animate-spin" : ""}`}
              />
              Refresh
            </Button>
          </div>

          <div className="border-b px-6 py-3">
            <Tabs
              value={filter}
              onValueChange={(value) => setFilter(value as BookingFilter)}
            >
              <TabsList className="flex h-auto w-full flex-wrap justify-start gap-1">
                {FILTERS.map((item) => (
                  <TabsTrigger key={item} value={item} className="text-xs">
                    {item === "ALL"
                      ? "All"
                      : item.charAt(0) + item.slice(1).toLowerCase()}
                  </TabsTrigger>
                ))}
              </TabsList>
            </Tabs>
          </div>

          <ScrollArea className="max-h-[60vh] flex-1 px-6 py-4">
            <div ref={listRef} className="space-y-4">
              {error && (
                <Alert variant="destructive">
                  <AlertCircle className="size-4" />
                  <AlertDescription>{error}</AlertDescription>
                </Alert>
              )}

              {message && (
                <Alert
                  role="status"
                  className="border-emerald-500/40 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300"
                >
                  <CheckCircle2 className="size-4" />
                  <AlertDescription className="text-emerald-700 dark:text-emerald-300">
                    {message}
                  </AlertDescription>
                </Alert>
              )}

              {loading ? (
                <div className="space-y-3">
                  <Skeleton className="h-36 w-full rounded-xl" />
                  <Skeleton className="h-36 w-full rounded-xl" />
                </div>
              ) : filteredBookings.length === 0 ? (
                <Card className="border-dashed text-center">
                  <CardContent className="flex flex-col items-center gap-2 py-10">
                    <Ticket className="size-9 text-muted-foreground" />
                    <h3 className="font-semibold">No bookings found</h3>
                    <p className="text-sm text-muted-foreground">
                      {filter === "ALL"
                        ? "Your future experiences will appear here."
                        : "No reservations match this filter."}
                    </p>
                  </CardContent>
                </Card>
              ) : (
                filteredBookings.map((booking) => {
                  const status = effectiveStatus(booking, now);
                  const info = bookingInfo[booking.showId];
                  const remainingMs = Date.parse(booking.expiresAt) - now;
                  const seatLabels = booking.showSeatIds.map(
                    (id) => info?.seatLabels[id] ?? `Seat #${id}`,
                  );

                  return (
                    <Card
                      key={booking.reservationId}
                      className="js-booking-card"
                    >
                      <CardHeader className="pb-2">
                        <div className="flex items-start justify-between gap-3">
                          <div className="space-y-1">
                            <span className="text-[11px] font-semibold tracking-wider text-muted-foreground uppercase">
                              Event Reservation
                            </span>
                            <CardTitle className="text-lg">
                              {info?.eventTitle ?? `Show #${booking.showId}`}
                            </CardTitle>
                          </div>

                          <Badge
                            variant="outline"
                            className={statusBadgeClasses(status)}
                          >
                            {status}
                          </Badge>
                        </div>
                      </CardHeader>

                      <CardContent className="space-y-3">
                        <div className="flex flex-wrap gap-4 text-xs text-muted-foreground">
                          {info?.showTime && (
                            <span className="inline-flex items-center gap-1.5">
                              <CalendarDays className="size-3.5" />
                              {formatDate(info.showTime)}
                            </span>
                          )}
                          {info?.venue && (
                            <span className="inline-flex items-center gap-1.5">
                              <MapPin className="size-3.5" />
                              {info.venue}
                            </span>
                          )}
                        </div>

                        <div className="flex flex-wrap gap-1.5">
                          {seatLabels.map((label, i) => (
                            <Badge key={`${label}-${i}`} variant="secondary">
                              {label}
                            </Badge>
                          ))}
                        </div>

                        <Separator />

                        <div className="flex items-center justify-between text-sm">
                          <span className="text-muted-foreground">
                            {booking.showSeatIds.length} seat(s)
                          </span>
                          <strong className="text-base">
                            {formatPrice(Number(booking.totalPrice))}
                          </strong>
                        </div>

                        {status === "HELD" && (
                          <div className="flex items-center gap-2 rounded-lg border border-amber-500/30 bg-amber-500/10 px-3 py-2 text-xs text-amber-700 dark:text-amber-300">
                            <Clock3 className="size-4 shrink-0" />
                            <span>Hold expires in</span>
                            <strong className="ml-auto font-mono text-sm">
                              {formatCountdown(remainingMs)}
                            </strong>
                          </div>
                        )}

                        {status === "HELD" && (
                          <p className="text-xs text-muted-foreground">
                            This is a temporary hold, not a confirmed ticket.
                            Complete payment before the timer expires to issue
                            your QR tickets.
                          </p>
                        )}
                      </CardContent>

                      <CardFooter className="flex flex-wrap items-center justify-between gap-3 py-3">
                        <div className="flex flex-col gap-0.5 text-xs">
                          <span className="text-muted-foreground">
                            Reservation ID
                          </span>
                          <code className="font-mono text-[11px]">
                            {booking.reservationId}
                          </code>
                        </div>

                        <div className="flex items-center gap-2">
                          {status === "CONFIRMED" && onViewTickets && (
                            <Button
                              type="button"
                              size="sm"
                              onClick={() =>
                                onViewTickets(booking.reservationId)
                              }
                            >
                              <QrCode className="size-4" />
                              View Tickets
                            </Button>
                          )}

                          {status === "HELD" && (
                            <Button
                              type="button"
                              variant="destructive"
                              size="sm"
                              disabled={cancellingId !== null}
                              onClick={() =>
                                setPendingCancelId(booking.reservationId)
                              }
                            >
                              <XCircle className="size-4" />
                              {cancellingId === booking.reservationId
                                ? "Cancelling..."
                                : "Cancel"}
                            </Button>
                          )}
                        </div>
                      </CardFooter>
                    </Card>
                  );
                })
              )}
            </div>
          </ScrollArea>
        </DialogContent>
      </Dialog>

      <AlertDialog
        open={pendingCancelId !== null}
        onOpenChange={(open) => {
          if (!open) setPendingCancelId(null);
        }}
      >
        <AlertDialogContent>
          <AlertDialogHeader>
            <AlertDialogTitle>Cancel this reservation?</AlertDialogTitle>
            <AlertDialogDescription>
              This will release your held seats immediately so other attendees
              can book them.
            </AlertDialogDescription>
          </AlertDialogHeader>
          <AlertDialogFooter>
            <AlertDialogCancel>Keep Hold</AlertDialogCancel>
            <AlertDialogAction
              variant="destructive"
              onClick={() => {
                if (pendingCancelId) {
                  void confirmCancelBooking(pendingCancelId);
                }
              }}
            >
              Yes, Cancel Reservation
            </AlertDialogAction>
          </AlertDialogFooter>
        </AlertDialogContent>
      </AlertDialog>
    </>
  );
}
