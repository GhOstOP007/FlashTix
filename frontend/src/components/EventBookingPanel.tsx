import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { toast } from "sonner";
import {
  AlertCircle,
  Armchair,
  CalendarDays,
  CheckCircle2,
  Clock3,
  LockKeyhole,
  RefreshCw,
  Ticket,
  XCircle,
} from "lucide-react";

import { Alert, AlertDescription, AlertTitle } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Separator } from "@/components/ui/separator";
import { Skeleton } from "@/components/ui/skeleton";
import {
  Tooltip,
  TooltipContent,
  TooltipTrigger,
} from "@/components/ui/tooltip";
import { extractApiError, toFriendlyError } from "@/lib/apiError";
import { gsap, prefersReducedMotion, useGSAP } from "@/lib/gsap";
import { useAuth } from "../context/AuthContext";
import RazorpayCheckoutButton from "./RazorpayCheckoutButton";
import type { FulfillmentResult } from "./RazorpayCheckoutButton";

type SeatStatus = "AVAILABLE" | "HELD" | "BOOKED" | "BLOCKED";

interface Show {
  id: number;
  eventId: number;
  venueId: number;
  startTime: string;
  status: string;
  totalSeats: number;
}

interface ShowSeat {
  id: number;
  seatId: number;
  rowLabel: string;
  seatNumber: number;
  seatType: string;
  price: number;
  status: SeatStatus;
}

interface Reservation {
  reservationId: string;
  showId: number;
  showSeatIds: number[];
  status: string;
  totalPrice: number;
  expiresAt: string;
  createdAt: string;
}

interface EventBookingPanelProps {
  eventId: number;
  onRequireAuth: () => void;
  onViewTickets?: (reservationId: string) => void;
}

interface PendingAttempt {
  fingerprint: string;
  idempotencyKey: string;
}

const MAX_SEATS = 6;

function formatCurrency(value: number) {
  return new Intl.NumberFormat("en-IN", {
    style: "currency",
    currency: "INR",
  }).format(value);
}

function formatShowTime(value: string) {
  return new Intl.DateTimeFormat("en-IN", {
    dateStyle: "medium",
    timeStyle: "short",
    timeZone: "Asia/Kolkata",
  }).format(new Date(value));
}

function formatCountdown(milliseconds: number) {
  const secondsLeft = Math.max(0, Math.ceil(milliseconds / 1000));
  const minutes = Math.floor(secondsLeft / 60);
  const seconds = secondsLeft % 60;
  return `${String(minutes).padStart(2, "0")}:${String(seconds).padStart(2, "0")}`;
}

function reservationKey(userId: string, showId: number) {
  return `flashtix:reservation:${userId}:${showId}`;
}

function attemptKey(userId: string, showId: number) {
  return `flashtix:attempt:${userId}:${showId}`;
}

function readAttempt(key: string): PendingAttempt | null {
  try {
    const raw = sessionStorage.getItem(key);
    if (!raw) return null;
    const value: unknown = JSON.parse(raw);
    if (!value || typeof value !== "object") return null;
    const attempt = value as Record<string, unknown>;
    if (
      typeof attempt.fingerprint !== "string" ||
      typeof attempt.idempotencyKey !== "string"
    )
      return null;
    return {
      fingerprint: attempt.fingerprint,
      idempotencyKey: attempt.idempotencyKey,
    };
  } catch {
    return null;
  }
}

export default function EventBookingPanel({
  eventId,
  onRequireAuth,
  onViewTickets,
}: EventBookingPanelProps) {
  const { user, accessToken, isAuthenticated, logout } = useAuth();

  const [shows, setShows] = useState<Show[]>([]);
  const [selectedShowId, setSelectedShowId] = useState<number | null>(null);
  const [seats, setSeats] = useState<ShowSeat[]>([]);
  const [selectedSeatIds, setSelectedSeatIds] = useState<number[]>([]);
  const [reservation, setReservation] = useState<Reservation | null>(null);
  const [confirmedReservationId, setConfirmedReservationId] = useState<
    string | null
  >(null);
  const [loadingShows, setLoadingShows] = useState(true);
  const [loadingSeats, setLoadingSeats] = useState(false);
  const [restoring, setRestoring] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [cancelling, setCancelling] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [message, setMessage] = useState<string | null>(null);
  const [refreshKey, setRefreshKey] = useState(0);
  const [now, setNow] = useState(() => Date.now());

  const panelRef = useRef<HTMLDivElement | null>(null);
  const stageBeamRef = useRef<HTMLDivElement | null>(null);

  const userId = user?.userId ?? null;

  const refreshSeats = useCallback(() => {
    setLoadingSeats(true);
    setRefreshKey((previous) => previous + 1);
  }, []);

  useEffect(() => {
    const controller = new AbortController();

    async function loadShows() {
      try {
        const response = await fetch(`/api/shows?eventId=${eventId}`, {
          signal: controller.signal,
        });
        if (!response.ok)
          throw new Error(await extractApiError(response, "events"));
        const data: Show[] = await response.json();
        if (!Array.isArray(data))
          throw new Error("Invalid showtimes response.");
        if (controller.signal.aborted) return;
        setShows(data);
        if (data.length > 0) {
          setLoadingSeats(true);
          setSelectedShowId(data[0].id);
        } else {
          setSelectedShowId(null);
        }
      } catch (err) {
        if (!controller.signal.aborted) {
          const msg = toFriendlyError(err, "Unable to load showtimes right now.");
          setError(msg);
          toast.error(msg);
        }
      } finally {
        if (!controller.signal.aborted) setLoadingShows(false);
      }
    }

    void loadShows();
    return () => controller.abort();
  }, [eventId]);

  useEffect(() => {
    if (selectedShowId === null) {
      return;
    }
    const controller = new AbortController();
    const showId = selectedShowId;

    async function loadSeats() {
      try {
        const response = await fetch(`/api/shows/${showId}/seats`, {
          signal: controller.signal,
        });
        if (!response.ok)
          throw new Error(await extractApiError(response, "events"));
        const data: ShowSeat[] = await response.json();
        if (!Array.isArray(data))
          throw new Error("Invalid seat availability response.");
        if (!controller.signal.aborted) {
          setSeats(data);
          setSelectedSeatIds((ids) =>
            ids.filter((id) =>
              data.some((s) => s.id === id && s.status === "AVAILABLE"),
            ),
          );
        }
      } catch (err) {
        if (!controller.signal.aborted) {
          const msg = toFriendlyError(
            err,
            "Unable to load seat availability right now.",
          );
          setError(msg);
          toast.error(msg);
        }
      } finally {
        if (!controller.signal.aborted) setLoadingSeats(false);
      }
    }

    void loadSeats();
    return () => controller.abort();
  }, [selectedShowId, refreshKey]);

  useEffect(() => {
    let cancelled = false;

    if (selectedShowId === null || !userId || !accessToken) return;

    const showId = selectedShowId;
    const key = reservationKey(userId, showId);
    const savedId = sessionStorage.getItem(key);
    if (!savedId) return;

    async function restore() {
      setRestoring(true);
      try {
        const response = await fetch(
          `/api/reservations/${encodeURIComponent(savedId!)}`,
          {
            headers: { Authorization: `Bearer ${accessToken}` },
          },
        );
        if (cancelled) return;

        if (!response.ok) {
          if (response.status === 404 || response.status === 410) {
            sessionStorage.removeItem(key);
          }
          return;
        }

        const data: Reservation = await response.json();
        if (cancelled) return;
        if (data.status === "HELD" && Date.parse(data.expiresAt) > Date.now()) {
          setReservation(data);
          refreshSeats();
        } else {
          sessionStorage.removeItem(key);
          if (data.status === "CONFIRMED") {
            setConfirmedReservationId(data.reservationId);
            setMessage(
              "Your booking is already confirmed. View it in My Bookings.",
            );
          }
        }
      } catch {
        // Keep the saved reservation ID for the next attempt.
      } finally {
        if (!cancelled) setRestoring(false);
      }
    }

    void restore();
    return () => {
      cancelled = true;
    };
  }, [selectedShowId, userId, accessToken, refreshSeats]);

  useEffect(() => {
    const interval = window.setInterval(() => {
      const currentNow = Date.now();
      setNow(currentNow);
      if (reservation && Date.parse(reservation.expiresAt) <= currentNow) {
        if (userId) {
          sessionStorage.removeItem(reservationKey(userId, reservation.showId));
        }
        setReservation(null);
        setSelectedSeatIds([]);
        const expiredMsg =
          "Your seat hold has expired. If you started a payment, check My Bookings before paying again.";
        setMessage(expiredMsg);
        toast.warning(expiredMsg);
        refreshSeats();
      }
    }, 1000);
    return () => window.clearInterval(interval);
  }, [reservation, userId, refreshSeats]);

  const seatRows = useMemo(() => {
    const rows = new Map<string, ShowSeat[]>();
    for (const seat of seats) {
      const group = rows.get(seat.rowLabel) ?? [];
      group.push(seat);
      rows.set(seat.rowLabel, group);
    }
    return Array.from(rows.entries())
      .sort(([a], [b]) => a.localeCompare(b, undefined, { numeric: true }))
      .map(([label, rowSeats]) => ({
        label,
        seats: rowSeats.sort((a, b) => a.seatNumber - b.seatNumber),
      }));
  }, [seats]);

  const selectedSeats = useMemo(
    () => seats.filter((seat) => selectedSeatIds.includes(seat.id)),
    [seats, selectedSeatIds],
  );
  const totalPrice = selectedSeats.reduce(
    (sum, seat) => sum + Number(seat.price),
    0,
  );
  const remainingMs = reservation
    ? Math.max(0, Date.parse(reservation.expiresAt) - now)
    : 0;

  useGSAP(
    () => {
      if (prefersReducedMotion() || loadingSeats || seatRows.length === 0) {
        return;
      }
      gsap.from(".js-seat-row", {
        y: 10,
        opacity: 0,
        duration: 0.3,
        stagger: 0.04,
        ease: "power2.out",
        clearProps: "transform,opacity",
      });
    },
    {
      dependencies: [selectedShowId, loadingSeats, seatRows.length],
      scope: panelRef,
    },
  );

  useGSAP(
    () => {
      if (prefersReducedMotion()) return;
      gsap.fromTo(
        ".js-summary-price",
        { scale: 1.12 },
        { scale: 1, duration: 0.35, ease: "back.out(2)", overwrite: "auto" },
      );
    },
    { dependencies: [selectedSeatIds.length], scope: panelRef },
  );

  function handleSeatMapPointerMove(e: React.MouseEvent<HTMLDivElement>) {
    if (!stageBeamRef.current || prefersReducedMotion()) return;
    const rect = e.currentTarget.getBoundingClientRect();
    if (rect.width === 0) return;
    const offset = ((e.clientX - rect.left) / rect.width - 0.5) * 90;
    gsap.to(stageBeamRef.current, {
      x: offset,
      duration: 0.35,
      ease: "power2.out",
      overwrite: "auto",
    });
  }

  function handleSeatMapPointerLeave() {
    if (!stageBeamRef.current) return;
    gsap.to(stageBeamRef.current, {
      x: 0,
      duration: 0.5,
      ease: "power3.out",
      overwrite: "auto",
    });
  }

  function toggleSeat(seat: ShowSeat, buttonEl?: HTMLElement) {
    if (
      seat.status !== "AVAILABLE" ||
      reservation ||
      restoring ||
      submitting ||
      cancelling ||
      confirmedReservationId
    )
      return;
    if (buttonEl && !prefersReducedMotion()) {
      gsap.fromTo(
        buttonEl,
        { scale: 0.84 },
        {
          scale: 1,
          duration: 0.35,
          ease: "back.out(2.4)",
          clearProps: "transform",
        },
      );
    }
    setError(null);
    setMessage(null);
    setSelectedSeatIds((previous) => {
      if (previous.includes(seat.id))
        return previous.filter((id) => id !== seat.id);
      if (previous.length >= MAX_SEATS) return previous;
      return [...previous, seat.id];
    });
  }

  function changeShow(showId: number) {
    if (submitting || cancelling || restoring || reservation) return;
    setSelectedShowId(showId);
    setSeats([]);
    setLoadingSeats(true);
    setSelectedSeatIds([]);
    setReservation(null);
    setError(null);
    setMessage(null);
    setConfirmedReservationId(null);
  }

  function requireLogin() {
    setError(null);
    onRequireAuth();
  }

  async function reserveSeats() {
    if (!isAuthenticated || !accessToken || !user) {
      requireLogin();
      return;
    }
    if (
      selectedShowId === null ||
      selectedSeatIds.length === 0 ||
      submitting ||
      restoring ||
      reservation ||
      confirmedReservationId
    )
      return;

    const showId = selectedShowId;
    const sortedIds = [...selectedSeatIds].sort((a, b) => a - b);
    const fingerprint = `${showId}:${sortedIds.join(",")}`;
    const key = attemptKey(user.userId, showId);
    const existingAttempt = readAttempt(key);
    const idempotencyKey =
      existingAttempt?.fingerprint === fingerprint
        ? existingAttempt.idempotencyKey
        : crypto.randomUUID();

    sessionStorage.setItem(
      key,
      JSON.stringify({ fingerprint, idempotencyKey }),
    );
    setSubmitting(true);
    setError(null);
    setMessage(null);

    try {
      const response = await fetch("/api/reservations", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${accessToken}`,
        },
        body: JSON.stringify({
          idempotencyKey,
          showId,
          showSeatIds: sortedIds,
        }),
      });

      if (response.status === 401) {
        logout();
        throw new Error("Your login has expired. Please sign in again.");
      }
      if (!response.ok) {
        if (response.status === 409) {
          sessionStorage.removeItem(key);
          refreshSeats();
        }
        throw new Error(await extractApiError(response, "reservation"));
      }

      const created: Reservation = await response.json();
      if (
        !created.reservationId ||
        created.status !== "HELD" ||
        Date.parse(created.expiresAt) <= Date.now()
      )
        throw new Error(
          "Reservation was not held successfully. Check My Bookings.",
        );

      sessionStorage.setItem(
        reservationKey(user.userId, created.showId),
        created.reservationId,
      );
      sessionStorage.removeItem(key);
      setReservation(created);
      setSelectedSeatIds([]);
      setNow(Date.now());
      const reserveMsg =
        "Seats reserved! Complete payment before the hold expires.";
      setMessage(reserveMsg);
      toast.success(reserveMsg);
      refreshSeats();
    } catch (err) {
      const msg = toFriendlyError(err, "Unable to reserve seats right now.");
      setError(msg);
      toast.error(msg);
    } finally {
      setSubmitting(false);
    }
  }

  async function cancelReservation() {
    if (!reservation || !accessToken || !user || cancelling) return;
    const current = reservation;
    setCancelling(true);
    setError(null);
    setMessage(null);

    try {
      const response = await fetch(
        `/api/reservations/${encodeURIComponent(current.reservationId)}/cancel`,
        {
          method: "POST",
          headers: { Authorization: `Bearer ${accessToken}` },
        },
      );
      if (response.status === 401) {
        logout();
        throw new Error("Your login has expired. Please sign in again.");
      }
      if (!response.ok) {
        throw new Error(await extractApiError(response, "reservation"));
      }

      sessionStorage.removeItem(reservationKey(user.userId, current.showId));
      setReservation(null);
      setSelectedSeatIds([]);
      const cancelMsg = "Reservation cancelled. Seats are now available.";
      setMessage(cancelMsg);
      toast.info(cancelMsg);
      refreshSeats();
    } catch (err) {
      const msg = toFriendlyError(err, "Unable to cancel reservation right now.");
      setError(msg);
      toast.error(msg);
    } finally {
      setCancelling(false);
    }
  }

  function handlePaymentConfirmed(result: FulfillmentResult) {
    if (!reservation || result.reservationId !== reservation.reservationId)
      return;
    if (
      result.reservationStatus !== "CONFIRMED" ||
      result.paymentOrderStatus !== "SUCCEEDED"
    )
      return;

    if (userId)
      sessionStorage.removeItem(reservationKey(userId, reservation.showId));
    setConfirmedReservationId(result.reservationId);
    setReservation(null);
    setSelectedSeatIds([]);
    setError(null);
    const confirmedMsg =
      "Payment verified. Your tickets are confirmed! Open My Bookings to view them.";
    setMessage(confirmedMsg);
    toast.success("Payment verified! Your tickets are confirmed.");
    refreshSeats();
  }

  return (
    <div ref={panelRef} className="space-y-5">
      <div className="flex items-center gap-2">
        <Ticket className="size-5 text-primary" />
        <h3 className="text-lg font-semibold">Book Your Seats</h3>
      </div>

      {!isAuthenticated && (
        <Alert className="flex flex-wrap items-center justify-between gap-3 bg-muted/50">
          <div className="flex items-center gap-2 text-sm">
            <LockKeyhole className="size-4 text-muted-foreground" />
            <span>Sign in to reserve seats for this event.</span>
          </div>
          <Button type="button" size="sm" onClick={requireLogin}>
            Sign In
          </Button>
        </Alert>
      )}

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

      <div className="space-y-2.5">
        <h4 className="flex items-center gap-2 text-sm font-medium">
          <CalendarDays className="size-4 text-muted-foreground" />
          Choose Your Show
        </h4>

        {loadingShows ? (
          <div className="flex gap-2">
            <Skeleton className="h-9 w-40 rounded-lg" />
            <Skeleton className="h-9 w-40 rounded-lg" />
          </div>
        ) : shows.length === 0 ? (
          <p className="text-sm text-muted-foreground">
            No upcoming shows are available.
          </p>
        ) : (
          <div className="flex flex-wrap gap-2">
            {shows.map((show) => {
              const active = selectedShowId === show.id;
              return (
                <Button
                  key={show.id}
                  type="button"
                  size="sm"
                  variant={active ? "default" : "outline"}
                  disabled={
                    submitting || cancelling || restoring || reservation !== null
                  }
                  onClick={() => changeShow(show.id)}
                >
                  <CalendarDays className="size-3.5" />
                  <span>{formatShowTime(show.startTime)}</span>
                </Button>
              );
            })}
          </div>
        )}
      </div>

      {selectedShowId !== null && (
        <div className="space-y-4">
          <Separator />

          <div className="flex items-center justify-between gap-2">
            <div>
              <h4 className="flex items-center gap-2 text-sm font-medium">
                <Armchair className="size-4 text-muted-foreground" />
                Select Your Seats
              </h4>
              <p className="text-xs text-muted-foreground">
                Select up to {MAX_SEATS} available seats.
              </p>
            </div>
            <Button
              type="button"
              variant="outline"
              size="sm"
              disabled={loadingSeats}
              onClick={refreshSeats}
            >
              <RefreshCw
                className={`size-3.5 ${loadingSeats ? "animate-spin" : ""}`}
              />
              Refresh
            </Button>
          </div>

          <div className="flex flex-col items-center gap-1.5 py-2">
            <div
              ref={stageBeamRef}
              className="h-1.5 w-3/4 rounded-full bg-gradient-to-r from-transparent via-primary/50 to-transparent will-change-transform"
            />
            <span className="text-[10px] font-semibold tracking-widest text-muted-foreground uppercase">
              Stage / Screen
            </span>
          </div>

          {loadingSeats ? (
            <div className="space-y-2 py-4">
              <Skeleton className="mx-auto h-8 w-3/4" />
              <Skeleton className="mx-auto h-8 w-4/5" />
              <Skeleton className="mx-auto h-8 w-3/4" />
            </div>
          ) : seatRows.length === 0 ? (
            <p className="py-4 text-center text-sm text-muted-foreground">
              No seats found for this show.
            </p>
          ) : (
            <div
              onMouseMove={handleSeatMapPointerMove}
              onMouseLeave={handleSeatMapPointerLeave}
              className="overflow-x-auto rounded-xl border bg-muted/20 p-4"
            >
              <div className="mx-auto flex w-max flex-col gap-2">
                {seatRows.map((row) => (
                  <div
                    className="js-seat-row flex items-center gap-1.5"
                    key={row.label}
                  >
                    <span className="w-6 text-center text-xs font-semibold text-muted-foreground">
                      {row.label}
                    </span>
                    {row.seats.map((seat) => {
                      const selected = selectedSeatIds.includes(seat.id);
                      const unavailable = seat.status !== "AVAILABLE";
                      const seatVariantClass = selected
                        ? "shadow-sm ring-2 ring-primary/30"
                        : seat.status === "AVAILABLE"
                          ? "border-border bg-background text-foreground hover:border-primary hover:bg-accent"
                          : seat.status === "HELD"
                            ? "border-amber-500/40 bg-amber-500/15 dark:bg-amber-500/20 text-amber-700 dark:text-amber-300 opacity-80"
                            : "border-border bg-muted dark:bg-muted text-muted-foreground opacity-45";

                      return (
                        <Tooltip key={seat.id}>
                          <TooltipTrigger
                            render={
                              <Button
                                type="button"
                                variant={selected ? "default" : "outline"}
                                size="icon-sm"
                                className={`h-8 w-8 text-xs font-medium ${seatVariantClass}`}
                                disabled={
                                  unavailable ||
                                  submitting ||
                                  cancelling ||
                                  restoring ||
                                  reservation !== null ||
                                  confirmedReservationId !== null
                                }
                                onClick={(e) => toggleSeat(seat, e.currentTarget)}
                                aria-label={`Seat ${seat.rowLabel}${seat.seatNumber}, ${seat.status}`}
                                aria-pressed={selected}
                              />
                            }
                          >
                            {seat.seatNumber}
                          </TooltipTrigger>
                          <TooltipContent>
                            {seat.rowLabel}
                            {seat.seatNumber} · {seat.status} ·{" "}
                            {formatCurrency(Number(seat.price))}
                          </TooltipContent>
                        </Tooltip>
                      );
                    })}
                    <span className="w-6 text-center text-xs font-semibold text-muted-foreground">
                      {row.label}
                    </span>
                  </div>
                ))}
              </div>
            </div>
          )}

          <div className="flex flex-wrap items-center justify-center gap-4 text-xs text-muted-foreground">
            <span className="inline-flex items-center gap-1.5">
              <span className="size-3 rounded-xs border bg-background" />
              Available
            </span>
            <span className="inline-flex items-center gap-1.5">
              <span className="size-3 rounded-xs bg-primary" />
              Selected
            </span>
            <span className="inline-flex items-center gap-1.5">
              <span className="size-3 rounded-xs border border-amber-500/50 bg-amber-500/25" />
              Held
            </span>
            <span className="inline-flex items-center gap-1.5">
              <span className="size-3 rounded-xs bg-muted opacity-60" />
              Booked
            </span>
          </div>

          {restoring ? (
            <Skeleton className="h-20 w-full rounded-xl" />
          ) : confirmedReservationId ? (
            <Card className="border-emerald-500/40 bg-emerald-500/5" role="status">
              <CardHeader className="pb-2">
                <CardTitle className="flex items-center gap-2 text-base text-emerald-700 dark:text-emerald-300">
                  <CheckCircle2 className="size-5" />
                  Booking Confirmed
                </CardTitle>
              </CardHeader>
              <CardContent className="space-y-3 text-sm">
                <p className="text-muted-foreground">
                  Your seats are confirmed and unique QR tickets have been
                  issued.
                </p>
                <code className="block rounded-md border bg-background px-2.5 py-1.5 font-mono text-xs">
                  {confirmedReservationId}
                </code>
                {onViewTickets && (
                  <Button
                    type="button"
                    onClick={() => onViewTickets(confirmedReservationId)}
                  >
                    <Ticket className="size-4" />
                    View QR Tickets
                  </Button>
                )}
              </CardContent>
            </Card>
          ) : reservation ? (
            <Card className="border-primary/30">
              <CardHeader className="pb-3">
                <div className="flex items-center justify-between gap-2">
                  <div>
                    <CardTitle className="flex items-center gap-2 text-base">
                      <Clock3 className="size-4 text-primary" />
                      Reservation Active
                    </CardTitle>
                    <p className="text-xs text-muted-foreground">
                      Your seats are temporarily held.
                    </p>
                  </div>
                  <Badge
                    variant="outline"
                    className="border-amber-500/40 bg-amber-500/10 font-mono text-sm font-semibold text-amber-700 dark:text-amber-300"
                  >
                    {formatCountdown(remainingMs)}
                  </Badge>
                </div>
              </CardHeader>

              <CardContent className="space-y-4">
                <div className="space-y-2 rounded-lg border bg-muted/30 p-3 text-xs">
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-muted-foreground">Reservation ID</span>
                    <code className="font-mono">
                      {reservation.reservationId}
                    </code>
                  </div>
                  <div className="flex items-center justify-between gap-2">
                    <span className="text-muted-foreground">Reserved seats</span>
                    <strong>{reservation.showSeatIds.length}</strong>
                  </div>
                  <Separator />
                  <div className="flex items-center justify-between gap-2 text-sm">
                    <span className="text-muted-foreground">Total amount</span>
                    <strong>
                      {formatCurrency(Number(reservation.totalPrice))}
                    </strong>
                  </div>
                </div>

                <p className="text-xs leading-relaxed text-muted-foreground">
                  Your seats are held temporarily. Use Razorpay Test Mode to
                  complete payment. Your booking is confirmed only after the
                  FlashTix backend verifies capture.
                </p>

                {isAuthenticated && accessToken && remainingMs > 0 && (
                  <RazorpayCheckoutButton
                    key={reservation.reservationId}
                    reservationId={reservation.reservationId}
                    accessToken={accessToken}
                    expiresAt={reservation.expiresAt}
                    customerName={user?.fullName ?? ""}
                    customerEmail={user?.email ?? ""}
                    onConfirmed={handlePaymentConfirmed}
                  />
                )}

                <Button
                  type="button"
                  variant="outline"
                  className="w-full text-destructive hover:bg-destructive/10 hover:text-destructive"
                  disabled={cancelling}
                  onClick={cancelReservation}
                >
                  <XCircle className="size-4" />
                  {cancelling ? "Cancelling..." : "Cancel Reservation"}
                </Button>

                <Alert variant="default" className="bg-muted/40">
                  <AlertTitle className="text-xs font-medium">
                    Payment safety note
                  </AlertTitle>
                  <AlertDescription className="text-xs">
                    Do not cancel or pay again if Razorpay has already reported
                    a payment.
                  </AlertDescription>
                </Alert>
              </CardContent>
            </Card>
          ) : (
            <Card className="bg-muted/20">
              <CardContent className="space-y-3 pt-4">
                <div className="flex items-center justify-between">
                  <span className="text-sm text-muted-foreground">
                    {selectedSeatIds.length} seat(s) selected
                  </span>
                  <strong className="js-summary-price inline-block text-lg">
                    {formatCurrency(totalPrice)}
                  </strong>
                </div>

                <Button
                  type="button"
                  size="lg"
                  className="w-full"
                  disabled={
                    submitting ||
                    restoring ||
                    loadingSeats ||
                    selectedSeatIds.length === 0
                  }
                  onClick={isAuthenticated ? reserveSeats : requireLogin}
                >
                  {isAuthenticated ? (
                    <Ticket className="size-4" />
                  ) : (
                    <LockKeyhole className="size-4" />
                  )}
                  {submitting
                    ? "Reserving..."
                    : isAuthenticated
                      ? "Reserve Seats"
                      : "Login to Reserve"}
                </Button>

                <p className="text-center text-xs text-muted-foreground">
                  Seats are held for five minutes after a successful reservation.
                </p>
              </CardContent>
            </Card>
          )}
        </div>
      )}
    </div>
  );
}
