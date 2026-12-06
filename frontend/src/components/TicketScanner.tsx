import { useEffect, useRef, useState, type FormEvent } from "react";

import {
  AlertTriangle,
  Ban,
  Camera,
  CameraOff,
  CheckCircle2,
  ScanLine,
  ShieldAlert,
  Ticket,
  X,
} from "lucide-react";

import { useAuth } from "../context/AuthContext";
import "./TicketScanner.css";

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
          throw new Error(`Unable to load events (HTTP ${res.status})`);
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
          setApiError(
            err instanceof Error ? err.message : "Failed to load events.",
          );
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
          throw new Error(`Unable to load shows (HTTP ${res.status})`);
        }
        const data = (await res.json()) as ShowOption[];
        if (!active || !Array.isArray(data)) {
          return;
        }
        setShows(data);
        setSelectedShowId(data.length > 0 ? data[0].id : null);
      } catch (err) {
        if (active) {
          setApiError(
            err instanceof Error ? err.message : "Failed to load showtimes.",
          );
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
        let msg = `Validation failed (HTTP ${response.status})`;
        try {
          const errBody = await response.json();
          if (typeof errBody.detail === "string") {
            msg = errBody.detail;
          } else if (typeof errBody.message === "string") {
            msg = errBody.message;
          }
        } catch {
          // Keep default status message.
        }
        throw new Error(msg);
      }

      const result = (await response.json()) as ValidationResult;
      setLatestResult(result);
      setRecentHistory((prev) => [result, ...prev].slice(0, 8));
    } catch (err) {
      setApiError(
        err instanceof Error ? err.message : "Ticket validation failed.",
      );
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
        return <CheckCircle2 size={24} />;
      case "ALREADY_USED":
        return <AlertTriangle size={24} />;
      case "CANCELLED":
        return <Ban size={24} />;
      default:
        return <ShieldAlert size={24} />;
    }
  }

  return (
    <div
      className="ticket-scanner-backdrop"
      onClick={() => {
        stopCamera();
        onClose();
      }}
    >
      <section
        className="ticket-scanner-modal"
        role="dialog"
        aria-modal="true"
        aria-labelledby="ticket-scanner-title"
        onClick={(e) => {
          e.stopPropagation();
        }}
      >
        <header className="ticket-scanner-header">
          <div>
            <span className="ticket-scanner-eyebrow">
              VENUE ENTRY CHECK-IN · {user?.role ?? "STAFF"}
            </span>
            <h2 id="ticket-scanner-title">Gate Ticket Scanner</h2>
            <p>
              Select the active showtime, scan a guest QR pass, or enter a
              ticket code manually.
            </p>
          </div>

          <button
            type="button"
            className="ticket-scanner-close"
            onClick={() => {
              stopCamera();
              onClose();
            }}
            aria-label="Close ticket scanner"
          >
            <X size={21} />
          </button>
        </header>

        <div className="ticket-scanner-controls">
          <label>
            <span>Event</span>
            <select
              value={selectedEventId ?? ""}
              onChange={(e) => setSelectedEventId(Number(e.target.value))}
            >
              {events.map((ev) => (
                <option key={ev.id} value={ev.id}>
                  {ev.title} ({ev.venueName})
                </option>
              ))}
            </select>
          </label>

          <label>
            <span>Showtime</span>
            <select
              value={selectedShowId ?? ""}
              onChange={(e) => setSelectedShowId(Number(e.target.value))}
            >
              {shows.map((show) => (
                <option key={show.id} value={show.id}>
                  Show #{show.id} · {formatShowTime(show.startTime)}
                </option>
              ))}
            </select>
          </label>
        </div>

        <div className="ticket-scanner-camera-card">
          <div className="ticket-scanner-camera-bar">
            <span>
              <ScanLine size={16} />
              Camera QR Scanner
            </span>
            <button
              type="button"
              className="ticket-scanner-camera-btn"
              onClick={() =>
                cameraActive ? stopCamera() : void startCamera()
              }
            >
              {cameraActive ? (
                <>
                  <CameraOff size={16} /> Stop Camera
                </>
              ) : (
                <>
                  <Camera size={16} /> Start Camera
                </>
              )}
            </button>
          </div>

          <div className="ticket-scanner-video-wrap">
            <video
              ref={videoRef}
              className={`ticket-scanner-video ${cameraActive ? "active" : ""}`}
              muted
              playsInline
            />
            {!cameraActive && (
              <div className="ticket-scanner-video-idle">
                <Camera size={32} />
                <span>Camera preview is paused</span>
              </div>
            )}
          </div>

          {cameraError && (
            <p className="ticket-scanner-camera-note">{cameraError}</p>
          )}
        </div>

        <form className="ticket-scanner-manual" onSubmit={handleManualSubmit}>
          <label htmlFor="manual-ticket-input">
            Manual Ticket Code or QR Token
          </label>
          <div className="ticket-scanner-manual-row">
            <input
              id="manual-ticket-input"
              type="text"
              value={manualInput}
              onChange={(e) => setManualInput(e.target.value)}
              placeholder="FTX-XXXXXXXXXX or FTX1...."
              autoComplete="off"
            />
            <button
              type="submit"
              disabled={
                submitting || selectedShowId === null || !manualInput.trim()
              }
            >
              <Ticket size={16} />
              {submitting ? "Checking..." : "Validate"}
            </button>
          </div>
        </form>

        {apiError && (
          <div className="ticket-scanner-error" role="alert">
            {apiError}
          </div>
        )}

        {latestResult && (
          <div
            className={`ticket-scanner-result ${latestResult.outcome
              .toLowerCase()
              .replace("_", "-")}`}
            role="status"
          >
            <div className="ticket-scanner-result-head">
              {outcomeIcon(latestResult.outcome)}
              <div>
                <strong>{latestResult.outcome.replace("_", " ")}</strong>
                <p>{latestResult.message}</p>
              </div>
            </div>

            {(latestResult.ticketCode ||
              latestResult.seatLabel ||
              latestResult.checkedInAt) && (
              <div className="ticket-scanner-result-meta">
                {latestResult.ticketCode && (
                  <span>Code: {latestResult.ticketCode}</span>
                )}
                {latestResult.seatLabel && (
                  <span>
                    Seat: {latestResult.seatLabel}
                    {latestResult.seatType ? ` (${latestResult.seatType})` : ""}
                  </span>
                )}
                {latestResult.checkedInAt && (
                  <span>
                    Checked in: {formatShowTime(latestResult.checkedInAt)}
                  </span>
                )}
              </div>
            )}
          </div>
        )}

        {recentHistory.length > 1 && (
          <div className="ticket-scanner-history">
            <h3>Recent Scans</h3>
            <ul>
              {recentHistory.slice(1).map((item, idx) => (
                <li key={`${item.ticketCode ?? "none"}-${idx}`}>
                  <span
                    className={`history-pill ${item.outcome
                      .toLowerCase()
                      .replace("_", "-")}`}
                  >
                    {item.outcome.replace("_", " ")}
                  </span>
                  <span>
                    {item.ticketCode ?? "Unknown"}
                    {item.seatLabel ? ` · Seat ${item.seatLabel}` : ""}
                  </span>
                </li>
              ))}
            </ul>
          </div>
        )}
      </section>
    </div>
  );
}
