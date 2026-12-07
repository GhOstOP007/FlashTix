import { useEffect, useRef, useState, type FormEvent } from "react";
import { toast } from "sonner";
import {
  AlertCircle,
  AlertTriangle,
  Ban,
  Camera,
  CameraOff,
  CheckCircle2,
  ScanLine,
  ShieldAlert,
  Ticket,
} from "lucide-react";

import { Alert, AlertDescription, AlertTitle } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { ScrollArea } from "@/components/ui/scroll-area";
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select";
import { Separator } from "@/components/ui/separator";
import { extractApiError, toFriendlyError } from "@/lib/apiError";
import { useAuth } from "../context/AuthContext";

interface EventOption {
  id: number;
  title: string;
  venueName: string;
  city: string;
}

interface ShowOption {
  id: number;
  eventId: number;
  venueId: number;
  startTime: string;
  status: string;
}

type ValidationOutcome = "VALID" | "INVALID" | "ALREADY_USED" | "CANCELLED";

interface ValidationResult {
  outcome: ValidationOutcome;
  message: string;
  ticketId: string | null;
  ticketCode: string | null;
  showId: number | null;
  eventTitle: string | null;
  venueName: string | null;
  seatLabel: string | null;
  seatType: string | null;
  checkedInAt: string | null;
  checkedInBy: string | null;
}

interface BarcodeDetection {
  rawValue?: string;
}

interface BarcodeDetectorLike {
  detect: (source: HTMLVideoElement) => Promise<BarcodeDetection[]>;
}

interface BarcodeDetectorConstructor {
  new (options?: { formats?: string[] }): BarcodeDetectorLike;
}

interface TicketScannerProps {
  onClose: () => void;
}

function formatShowTime(value: string) {
  return new Intl.DateTimeFormat("en-IN", {
    dateStyle: "medium",
    timeStyle: "short",
    timeZone: "Asia/Kolkata",
  }).format(new Date(value));
}

function outcomeClasses(outcome: ValidationOutcome): string {
  switch (outcome) {
    case "VALID":
      return "border-emerald-500/40 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300";
    case "ALREADY_USED":
      return "border-amber-500/40 bg-amber-500/10 text-amber-700 dark:text-amber-300";
    case "CANCELLED":
    case "INVALID":
    default:
      return "border-destructive/40 bg-destructive/10 text-destructive";
  }
}

export default function TicketScanner({ onClose }: TicketScannerProps) {
  const { user, accessToken } = useAuth();

  const [events, setEvents] = useState<EventOption[]>([]);
  const [selectedEventId, setSelectedEventId] = useState<number | null>(null);
  const [shows, setShows] = useState<ShowOption[]>([]);
  const [selectedShowId, setSelectedShowId] = useState<number | null>(null);

  const [manualInput, setManualInput] = useState("");
  const [submitting, setSubmitting] = useState(false);
  const [cameraActive, setCameraActive] = useState(false);
  const [cameraError, setCameraError] = useState<string | null>(null);
  const [apiError, setApiError] = useState<string | null>(null);
  const [latestResult, setLatestResult] = useState<ValidationResult | null>(
    null,
  );
  const [recentHistory, setRecentHistory] = useState<ValidationResult[]>([]);

  const videoRef = useRef<HTMLVideoElement | null>(null);
  const streamRef = useRef<MediaStream | null>(null);
  const lastScannedRef = useRef<{ value: string; at: number } | null>(null);
  const selectedShowIdRef = useRef<number | null>(null);
  const accessTokenRef = useRef<string | null>(accessToken);

  useEffect(() => {
    selectedShowIdRef.current = selectedShowId;
  }, [selectedShowId]);

  useEffect(() => {
    accessTokenRef.current = accessToken;
  }, [accessToken]);

  useEffect(() => {
    let active = true;

    async function loadEvents() {
      try {
        const res = await fetch("/api/events");
        if (!res.ok) {
          throw new Error(await extractApiError(res, "events"));
        }
        const data = (await res.json()) as EventOption[];
        if (!active || !Array.isArray(data)) {
          return;
        }
        setEvents(data);
        if (data.length > 0) {
          setSelectedEventId(data[0].id);
        }
      } catch (err) {
        if (active) {
          const msg = toFriendlyError(err, "Failed to load events right now.");
          setApiError(msg);
          toast.error(msg);
        }
      }
    }

    void loadEvents();
    return () => {
      active = false;
    };
  }, []);

  useEffect(() => {
    if (selectedEventId === null) {
      return;
    }

    let active = true;

    async function loadShows() {
      try {
        const res = await fetch(
          `/api/shows?eventId=${encodeURIComponent(selectedEventId!)}`,
        );
        if (!res.ok) {
          throw new Error(await extractApiError(res, "events"));
        }
        const data = (await res.json()) as ShowOption[];
        if (!active || !Array.isArray(data)) {
          return;
        }
        setShows(data);
        setSelectedShowId(data.length > 0 ? data[0].id : null);
      } catch (err) {
        if (active) {
          const msg = toFriendlyError(
            err,
            "Failed to load showtimes right now.",
          );
          setApiError(msg);
          toast.error(msg);
        }
      }
    }

    void loadShows();
    return () => {
      active = false;
    };
  }, [selectedEventId]);

  function stopCamera() {
    if (streamRef.current) {
      for (const track of streamRef.current.getTracks()) {
        track.stop();
      }
      streamRef.current = null;
    }
    if (videoRef.current) {
      videoRef.current.srcObject = null;
    }
    setCameraActive(false);
  }

  useEffect(() => {
    return () => {
      if (streamRef.current) {
        for (const track of streamRef.current.getTracks()) {
          track.stop();
        }
        streamRef.current = null;
      }
    };
  }, []);

  async function submitValidation(payload: {
    qrPayload?: string;
    ticketCode?: string;
  }) {
    const showId = selectedShowIdRef.current;
    const token = accessTokenRef.current;
    if (!showId || !token) {
      setApiError("Select a showtime and sign in with a staff account.");
      return;
    }

    setSubmitting(true);
    setApiError(null);

    try {
      const response = await fetch("/api/admin/tickets/validate", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${token}`,
        },
        body: JSON.stringify({
          showId,
          qrPayload: payload.qrPayload ?? null,
          ticketCode: payload.ticketCode ?? null,
        }),
      });

      if (!response.ok) {
        throw new Error(await extractApiError(response, "scanner"));
      }

      const result = (await response.json()) as ValidationResult;
      setLatestResult(result);
      setRecentHistory((prev) => [result, ...prev].slice(0, 8));
      if (result.outcome === "VALID") {
        toast.success(result.message || "Ticket verified and checked in.");
      } else if (
        result.outcome === "ALREADY_USED" ||
        result.outcome === "CANCELLED"
      ) {
        toast.warning(result.message || "Ticket cannot be admitted.");
      } else {
        toast.error(result.message || "Ticket is not valid for entry.");
      }
    } catch (err) {
      const msg = toFriendlyError(err, "Ticket validation failed right now.");
      setApiError(msg);
      toast.error(msg);
    } finally {
      setSubmitting(false);
    }
  }

  async function startCamera() {
    setCameraError(null);

    if (!navigator.mediaDevices?.getUserMedia) {
      setCameraError(
        "Camera access is not available in this browser. Use manual ticket entry below.",
      );
      return;
    }

    const Detector = (
      window as unknown as { BarcodeDetector?: BarcodeDetectorConstructor }
    ).BarcodeDetector;

    if (!Detector) {
      setCameraError(
        "Browser BarcodeDetector API is unavailable here. Use manual QR/ticket code lookup below.",
      );
      return;
    }

    try {
      const stream = await navigator.mediaDevices.getUserMedia({
        video: { facingMode: "environment" },
      });
      streamRef.current = stream;
      if (videoRef.current) {
        videoRef.current.srcObject = stream;
        await videoRef.current.play();
      }
      setCameraActive(true);
    } catch (err) {
      setCameraError(
        err instanceof Error
          ? `Camera permission denied or unavailable: ${err.message}`
          : "Unable to open camera.",
      );
      stopCamera();
    }
  }

  useEffect(() => {
    if (!cameraActive) {
      return;
    }

    const Detector = (
      window as unknown as { BarcodeDetector?: BarcodeDetectorConstructor }
    ).BarcodeDetector;

    if (!Detector) {
      return;
    }

    const detector = new Detector({ formats: ["qr_code"] });
    let cancelled = false;
    let timerId: number | null = null;

    async function scanFrame() {
      if (cancelled || !videoRef.current) {
        return;
      }

      if (videoRef.current.readyState >= 2) {
        try {
          const codes = await detector.detect(videoRef.current);
          const raw = codes[0]?.rawValue?.trim();
          if (raw) {
            const now = Date.now();
            const last = lastScannedRef.current;
            if (!last || last.value !== raw || now - last.at > 2500) {
              lastScannedRef.current = { value: raw, at: now };
              if (raw.startsWith("FTX1.")) {
                await submitValidation({ qrPayload: raw });
              } else {
                await submitValidation({ ticketCode: raw });
              }
            }
          }
        } catch {
          // Ignore transient frame decode errors while scanning.
        }
      }

      if (!cancelled) {
        timerId = window.setTimeout(() => void scanFrame(), 350);
      }
    }

    timerId = window.setTimeout(() => void scanFrame(), 350);

    return () => {
      cancelled = true;
      if (timerId !== null) {
        window.clearTimeout(timerId);
      }
    };
  }, [cameraActive]);

  function handleManualSubmit(e: FormEvent) {
    e.preventDefault();
    const trimmed = manualInput.trim();
    if (!trimmed) {
      return;
    }

    if (trimmed.startsWith("FTX1.")) {
      void submitValidation({ qrPayload: trimmed });
    } else {
      void submitValidation({ ticketCode: trimmed });
    }
  }

  function outcomeIcon(outcome: ValidationOutcome) {
    switch (outcome) {
      case "VALID":
        return <CheckCircle2 className="size-5 shrink-0" />;
      case "ALREADY_USED":
        return <AlertTriangle className="size-5 shrink-0" />;
      case "CANCELLED":
        return <Ban className="size-5 shrink-0" />;
      default:
        return <ShieldAlert className="size-5 shrink-0" />;
    }
  }

  const selectedEvent = events.find((e) => e.id === selectedEventId);
  const selectedShow = shows.find((s) => s.id === selectedShowId);

  return (
    <Dialog
      open
      onOpenChange={(open) => {
        if (!open) {
          stopCamera();
          onClose();
        }
      }}
    >
      <DialogContent className="flex max-h-[92vh] flex-col gap-0 overflow-hidden p-0 sm:max-w-2xl">
        <DialogHeader className="border-b px-6 py-5">
          <span className="text-[11px] font-semibold tracking-widest text-primary uppercase">
            Venue Entry Check-In · {user?.role ?? "STAFF"}
          </span>
          <DialogTitle id="ticket-scanner-title" className="text-2xl font-bold">
            Gate Ticket Scanner
          </DialogTitle>
          <DialogDescription>
            Select the active showtime, scan a guest QR pass, or enter a ticket
            code manually.
          </DialogDescription>
        </DialogHeader>

        <ScrollArea className="max-h-[75vh] flex-1 px-6 py-5">
          <div className="space-y-5">
            <div className="grid gap-4 sm:grid-cols-2">
              <div className="space-y-1.5">
                <Label>Event</Label>
                <Select
                  value={selectedEventId !== null ? String(selectedEventId) : ""}
                  onValueChange={(value) => {
                    if (value) setSelectedEventId(Number(value));
                  }}
                >
                  <SelectTrigger className="w-full">
                    <SelectValue placeholder="Select event">
                      {selectedEvent
                        ? `${selectedEvent.title} (${selectedEvent.venueName})`
                        : undefined}
                    </SelectValue>
                  </SelectTrigger>
                  <SelectContent>
                    {events.map((ev) => (
                      <SelectItem key={ev.id} value={String(ev.id)}>
                        {ev.title} ({ev.venueName})
                      </SelectItem>
                    ))}
                  </SelectContent>
                </Select>
              </div>

              <div className="space-y-1.5">
                <Label>Showtime</Label>
                <Select
                  value={selectedShowId !== null ? String(selectedShowId) : ""}
                  onValueChange={(value) => {
                    if (value) setSelectedShowId(Number(value));
                  }}
                >
                  <SelectTrigger className="w-full">
                    <SelectValue placeholder="Select showtime">
                      {selectedShow
                        ? `Show #${selectedShow.id} · ${formatShowTime(selectedShow.startTime)}`
                        : undefined}
                    </SelectValue>
                  </SelectTrigger>
                  <SelectContent>
                    {shows.map((show) => (
                      <SelectItem key={show.id} value={String(show.id)}>
                        Show #{show.id} · {formatShowTime(show.startTime)}
                      </SelectItem>
                    ))}
                  </SelectContent>
                </Select>
              </div>
            </div>

            <Card>
              <CardHeader className="flex flex-row items-center justify-between space-y-0 pb-3">
                <CardTitle className="flex items-center gap-2 text-sm font-medium">
                  <ScanLine className="size-4 text-primary" />
                  Camera QR Scanner
                </CardTitle>
                <Button
                  type="button"
                  size="sm"
                  variant={cameraActive ? "destructive" : "outline"}
                  onClick={() =>
                    cameraActive ? stopCamera() : void startCamera()
                  }
                >
                  {cameraActive ? (
                    <>
                      <CameraOff className="size-4" /> Stop Camera
                    </>
                  ) : (
                    <>
                      <Camera className="size-4" /> Start Camera
                    </>
                  )}
                </Button>
              </CardHeader>

              <CardContent className="space-y-3">
                <div className="relative flex aspect-video w-full items-center justify-center overflow-hidden rounded-lg border bg-muted">
                  <video
                    ref={videoRef}
                    className={`size-full object-cover ${cameraActive ? "block" : "hidden"}`}
                    muted
                    playsInline
                  />
                  {!cameraActive && (
                    <div className="flex flex-col items-center gap-2 text-xs text-muted-foreground">
                      <Camera className="size-8" />
                      <span>Camera preview is paused</span>
                    </div>
                  )}
                </div>

                {cameraError && (
                  <Alert variant="default" className="bg-muted/50">
                    <AlertDescription className="text-xs">
                      {cameraError}
                    </AlertDescription>
                  </Alert>
                )}
              </CardContent>
            </Card>

            <form className="space-y-2" onSubmit={handleManualSubmit}>
              <Label htmlFor="manual-ticket-input">
                Manual Ticket Code or QR Token
              </Label>
              <div className="flex gap-2">
                <Input
                  id="manual-ticket-input"
                  type="text"
                  className="font-mono"
                  value={manualInput}
                  onChange={(e) => setManualInput(e.target.value)}
                  placeholder="FTX-XXXXXXXXXX or FTX1...."
                  autoComplete="off"
                />
                <Button
                  type="submit"
                  disabled={
                    submitting ||
                    selectedShowId === null ||
                    !manualInput.trim()
                  }
                >
                  <Ticket className="size-4" />
                  {submitting ? "Checking..." : "Validate"}
                </Button>
              </div>
            </form>

            {apiError && (
              <Alert variant="destructive">
                <AlertCircle className="size-4" />
                <AlertDescription>{apiError}</AlertDescription>
              </Alert>
            )}

            {latestResult && (
              <Alert
                role="status"
                className={outcomeClasses(latestResult.outcome)}
              >
                {outcomeIcon(latestResult.outcome)}
                <AlertTitle className="font-semibold">
                  {latestResult.outcome.replace("_", " ")}
                </AlertTitle>
                <AlertDescription className="space-y-2 text-current">
                  <p>{latestResult.message}</p>
                  {(latestResult.ticketCode ||
                    latestResult.seatLabel ||
                    latestResult.checkedInAt) && (
                    <div className="flex flex-wrap gap-2 pt-1 text-xs">
                      {latestResult.ticketCode && (
                        <Badge variant="outline" className="font-mono">
                          Code: {latestResult.ticketCode}
                        </Badge>
                      )}
                      {latestResult.seatLabel && (
                        <Badge variant="outline">
                          Seat: {latestResult.seatLabel}
                          {latestResult.seatType
                            ? ` (${latestResult.seatType})`
                            : ""}
                        </Badge>
                      )}
                      {latestResult.checkedInAt && (
                        <Badge variant="outline">
                          Checked in: {formatShowTime(latestResult.checkedInAt)}
                        </Badge>
                      )}
                    </div>
                  )}
                </AlertDescription>
              </Alert>
            )}

            {recentHistory.length > 1 && (
              <div className="space-y-2">
                <Separator />
                <h3 className="text-sm font-semibold">Recent Scans</h3>
                <div className="space-y-1.5">
                  {recentHistory.slice(1).map((item, idx) => (
                    <div
                      key={`${item.ticketCode ?? "none"}-${idx}`}
                      className="flex items-center justify-between rounded-lg border bg-muted/30 px-3 py-2 text-xs"
                    >
                      <Badge
                        variant="outline"
                        className={outcomeClasses(item.outcome)}
                      >
                        {item.outcome.replace("_", " ")}
                      </Badge>
                      <span className="font-mono text-muted-foreground">
                        {item.ticketCode ?? "Unknown"}
                        {item.seatLabel ? ` · Seat ${item.seatLabel}` : ""}
                      </span>
                    </div>
                  ))}
                </div>
              </div>
            )}
          </div>
        </ScrollArea>
      </DialogContent>
    </Dialog>
  );
}
