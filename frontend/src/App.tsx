import { useEffect, useMemo, useRef, useState } from "react";
import {
  AlertCircle,
  ArrowRight,
  CalendarDays,
  Clock3,
  LayoutDashboard,
  LogIn,
  LogOut,
  MapPin,
  QrCode,
  ScanLine,
  Search,
  Sparkles,
  Ticket,
  TicketCheck,
  UserRound,
} from "lucide-react";

import AdminDashboard from "./components/AdminDashboard";
import AuthModal from "./components/AuthModal";
import EventBookingPanel from "./components/EventBookingPanel";
import { ModeToggle } from "./components/mode-toggle";
import MyBookings from "./components/MyBookings";
import MyTickets from "./components/MyTickets";
import TicketScanner from "./components/TicketScanner";
import { Alert, AlertDescription, AlertTitle } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import {
  Card,
  CardContent,
  CardDescription,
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
import { Input } from "@/components/ui/input";
import { ScrollArea } from "@/components/ui/scroll-area";
import { Separator } from "@/components/ui/separator";
import { Skeleton } from "@/components/ui/skeleton";
import { Tabs, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { toast } from "sonner";

import { extractApiError, toFriendlyError } from "@/lib/apiError";
import { useAuth } from "./context/AuthContext";
import {
  applyPointerTilt,
  gsap,
  Observer,
  prefersReducedMotion,
  resetPointerTilt,
  useGSAP,
} from "@/lib/gsap";

type Event = {
  id: number;
  title: string;
  description: string | null;
  category: string;
  startTime: string;
  venueName: string;
  city: string;
  posterUrl?: string | null;
  createdAt: string;
};

const categories = ["ALL", "CONCERT", "MOVIE", "SPORTS", "COMEDY", "THEATRE"];

function formatDate(value: string): string {
  return new Intl.DateTimeFormat("en-IN", {
    day: "numeric",
    month: "short",
    year: "numeric",
    timeZone: "Asia/Kolkata",
  }).format(new Date(value));
}

function formatTime(value: string): string {
  return new Intl.DateTimeFormat("en-IN", {
    hour: "numeric",
    minute: "2-digit",
    hour12: true,
    timeZone: "Asia/Kolkata",
  }).format(new Date(value));
}

function readResetTokenFromUrl(): string | null {
  try {
    const params = new URLSearchParams(window.location.search);
    const token = params.get("resetToken")?.trim() ?? "";
    return token.length > 0 ? token : null;
  } catch {
    return null;
  }
}

function categoryGradient(category: string): string {
  switch (category.toUpperCase()) {
    case "CONCERT":
      return "from-indigo-600/80 via-violet-600/70 to-fuchsia-600/70";
    case "MOVIE":
      return "from-sky-600/80 via-blue-600/70 to-indigo-700/70";
    case "SPORTS":
      return "from-emerald-600/80 via-teal-600/70 to-cyan-700/70";
    case "COMEDY":
      return "from-amber-500/80 via-orange-600/70 to-rose-600/70";
    case "THEATRE":
      return "from-rose-600/80 via-pink-600/70 to-purple-700/70";
    default:
      return "from-primary/70 to-primary/40";
  }
}

function App() {
  const { user, isAuthenticated, logout } = useAuth();

  const [initialResetToken, setInitialResetToken] = useState<string | null>(
    () => readResetTokenFromUrl(),
  );
  const [authModalOpen, setAuthModalOpen] = useState(
    () => readResetTokenFromUrl() !== null,
  );
  const [myBookingsOpen, setMyBookingsOpen] = useState(false);
  const [myTicketsOpen, setMyTicketsOpen] = useState(false);
  const [scannerOpen, setScannerOpen] = useState(false);
  const [adminOpen, setAdminOpen] = useState(false);
  const [catalogRefreshKey, setCatalogRefreshKey] = useState(0);
  const [ticketReservationFilter, setTicketReservationFilter] = useState<
    string | null
  >(null);

  const [events, setEvents] = useState<Event[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [selectedEvent, setSelectedEvent] = useState<Event | null>(null);

  const [search, setSearch] = useState("");
  const [category, setCategory] = useState("ALL");

  const appRootRef = useRef<HTMLDivElement | null>(null);
  const heroRef = useRef<HTMLElement | null>(null);
  const heroSpotlightRef = useRef<HTMLDivElement | null>(null);
  const heroEmblemRef = useRef<HTMLDivElement | null>(null);
  const eventsSectionRef = useRef<HTMLElement | null>(null);

  const spotlightXRef = useRef<((value: number) => void) | null>(null);
  const spotlightYRef = useRef<((value: number) => void) | null>(null);
  const emblemXRef = useRef<((value: number) => void) | null>(null);
  const emblemYRef = useRef<((value: number) => void) | null>(null);

  useEffect(() => {
    const controller = new AbortController();

    async function loadEvents() {
      try {
        setLoading(true);
        const response = await fetch("/api/events", {
          signal: controller.signal,
        });
        if (!response.ok) {
          throw new Error(await extractApiError(response, "events"));
        }
        const data = (await response.json()) as Event[];
        if (!Array.isArray(data)) {
          throw new Error("Unexpected event response from the server.");
        }
        setEvents(data);
        setError(null);
      } catch (err) {
        if (controller.signal.aborted) {
          return;
        }
        const message = toFriendlyError(
          err,
          "Unable to load events right now. Please try again.",
        );
        setError(message);
        toast.error(message);
      } finally {
        if (!controller.signal.aborted) {
          setLoading(false);
        }
      }
    }

    void loadEvents();
    return () => controller.abort();
  }, [catalogRefreshKey]);

  const filteredEvents = useMemo(() => {
    const query = search.trim().toLowerCase();

    return events.filter((event) => {
      const matchesCategory =
        category === "ALL" || event.category.toUpperCase() === category;
      const searchableText = [event.title, event.city, event.venueName]
        .join(" ")
        .toLowerCase();
      return matchesCategory && searchableText.includes(query);
    });
  }, [events, search, category]);

  useGSAP(
    () => {
      if (prefersReducedMotion()) {
        return;
      }

      gsap.from(".js-hero-stagger", {
        y: 20,
        opacity: 0,
        duration: 0.6,
        stagger: 0.08,
        ease: "power3.out",
        clearProps: "transform,opacity",
      });

      gsap.to(".js-scroll-progress", {
        scaleX: 1,
        ease: "none",
        scrollTrigger: {
          trigger: document.documentElement,
          start: "top top",
          end: "bottom bottom",
          scrub: 0.15,
        },
      });

      if (heroEmblemRef.current && heroRef.current) {
        gsap.to(heroEmblemRef.current, {
          rotation: 32,
          y: 26,
          ease: "none",
          scrollTrigger: {
            trigger: heroRef.current,
            start: "top top",
            end: "bottom top",
            scrub: true,
          },
        });
      }

      if (heroSpotlightRef.current) {
        spotlightXRef.current = gsap.quickTo(heroSpotlightRef.current, "x", {
          duration: 0.45,
          ease: "power3.out",
        });
        spotlightYRef.current = gsap.quickTo(heroSpotlightRef.current, "y", {
          duration: 0.45,
          ease: "power3.out",
        });
      }

      if (heroEmblemRef.current) {
        emblemXRef.current = gsap.quickTo(heroEmblemRef.current, "x", {
          duration: 0.55,
          ease: "power3.out",
        });
        emblemYRef.current = gsap.quickTo(heroEmblemRef.current, "y", {
          duration: 0.55,
          ease: "power3.out",
        });
      }

      const wheelResetCall = gsap.delayedCall(0.14, () => {
        gsap.to(".js-event-card", {
          skewY: 0,
          duration: 0.4,
          ease: "power2.out",
          overwrite: "auto",
        });
        gsap.to(".js-wheel-emblem", {
          scale: 1,
          duration: 0.5,
          ease: "elastic.out(1, 0.55)",
          overwrite: "auto",
        });
      });
      wheelResetCall.pause();

      Observer.create({
        target: window,
        type: "wheel,touch,scroll",
        tolerance: 8,
        onDown: () => {
          gsap.to(".js-nav-tagline", {
            opacity: 0.45,
            y: -2,
            duration: 0.25,
            ease: "power2.out",
          });
        },
        onUp: () => {
          gsap.to(".js-nav-tagline", {
            opacity: 1,
            y: 0,
            duration: 0.25,
            ease: "power2.out",
          });
        },
        onChangeY: (self) => {
          const skew = gsap.utils.clamp(-1.6, 1.6, self.deltaY * 0.025);
          const pulseScale = gsap.utils.clamp(
            0.94,
            1.08,
            1 + Math.abs(self.deltaY) * 0.0008,
          );

          gsap.to(".js-event-card", {
            skewY: skew,
            duration: 0.2,
            ease: "power1.out",
            overwrite: "auto",
          });
          gsap.to(".js-wheel-emblem", {
            scale: pulseScale,
            duration: 0.18,
            ease: "power2.out",
            overwrite: "auto",
          });
          wheelResetCall.restart(true);
        },
      });
    },
    { scope: appRootRef },
  );

  useGSAP(
    () => {
      if (prefersReducedMotion() || loading || filteredEvents.length === 0) {
        return;
      }

      gsap.from(".js-event-card", {
        y: 22,
        opacity: 0,
        scale: 0.97,
        duration: 0.45,
        stagger: { amount: 0.22, from: "start" },
        ease: "power2.out",
        clearProps: "transform,opacity",
      });
    },
    {
      dependencies: [loading, category, search, filteredEvents.length],
      scope: eventsSectionRef,
    },
  );

  function handleHeroPointerMove(e: React.MouseEvent<HTMLElement>) {
    if (!heroRef.current || prefersReducedMotion()) return;
    const rect = heroRef.current.getBoundingClientRect();
    const relX = e.clientX - rect.left;
    const relY = e.clientY - rect.top;

    spotlightXRef.current?.(relX - 160);
    spotlightYRef.current?.(relY - 160);

    const normX = relX / rect.width - 0.5;
    const normY = relY / rect.height - 0.5;
    emblemXRef.current?.(normX * 26);
    emblemYRef.current?.(normY * 18);
  }

  function handleHeroPointerLeave() {
    emblemXRef.current?.(0);
    emblemYRef.current?.(0);
  }

  function openEvent(event: Event) {
    setSelectedEvent(event);
  }

  function closeEvent() {
    setSelectedEvent(null);
  }

  function openLogin() {
    setInitialResetToken(null);
    setAuthModalOpen(true);
  }

  function closeLogin() {
    setAuthModalOpen(false);
    setInitialResetToken(null);
  }

  useEffect(() => {
    if (readResetTokenFromUrl()) {
      const url = new URL(window.location.href);
      url.searchParams.delete("resetToken");
      window.history.replaceState({}, "", url.toString());
    }
  }, []);

  function handleLogout() {
    setMyBookingsOpen(false);
    setMyTicketsOpen(false);
    setScannerOpen(false);
    setAdminOpen(false);
    setTicketReservationFilter(null);
    setAuthModalOpen(false);
    setSelectedEvent(null);
    logout();
    toast.info("You have been signed out.");
  }

  function openTicketsForReservation(reservationId?: string) {
    setSelectedEvent(null);
    setMyBookingsOpen(false);
    setScannerOpen(false);
    setAdminOpen(false);
    setTicketReservationFilter(reservationId ?? null);
    setMyTicketsOpen(true);
  }

  const canScanTickets =
    isAuthenticated && (user?.role === "STAFF" || user?.role === "ADMIN");
  const isAdmin = isAuthenticated && user?.role === "ADMIN";

  return (
    <div
      ref={appRootRef}
      className="flex min-h-screen flex-col bg-background text-foreground"
    >
      {/* NAVBAR */}
      <header className="sticky top-0 z-40 border-b bg-background/85 backdrop-blur-md">
        <div className="mx-auto flex max-w-6xl flex-wrap items-center justify-between gap-4 px-4 py-3 sm:px-6">
          <div className="flex items-center gap-4">
            <a
              href="/"
              className="flex items-center gap-2 text-xl font-extrabold tracking-tight text-foreground"
            >
              <span className="flex size-8 items-center justify-center rounded-lg bg-primary text-primary-foreground">
                <Ticket className="size-4" />
              </span>
              <span>FlashTix</span>
            </a>

            <span className="js-nav-tagline hidden text-xs text-muted-foreground lg:inline">
              Your next experience starts here.
            </span>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            {isAuthenticated && user ? (
              <>
                <Badge variant="secondary" className="h-8 gap-1.5 px-3 text-xs">
                  <UserRound className="size-3.5" />
                  {user.fullName}
                </Badge>

                <Button
                  type="button"
                  variant="outline"
                  size="sm"
                  onClick={() => {
                    setSelectedEvent(null);
                    setMyTicketsOpen(false);
                    setMyBookingsOpen(true);
                  }}
                >
                  <TicketCheck className="size-4" />
                  My Bookings
                </Button>

                <Button
                  type="button"
                  variant="outline"
                  size="sm"
                  onClick={() => openTicketsForReservation()}
                >
                  <QrCode className="size-4" />
                  My Tickets
                </Button>

                {canScanTickets && (
                  <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    onClick={() => {
                      setSelectedEvent(null);
                      setMyBookingsOpen(false);
                      setMyTicketsOpen(false);
                      setAdminOpen(false);
                      setScannerOpen(true);
                    }}
                  >
                    <ScanLine className="size-4" />
                    Gate Scanner
                  </Button>
                )}

                {isAdmin && (
                  <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    onClick={() => {
                      setSelectedEvent(null);
                      setMyBookingsOpen(false);
                      setMyTicketsOpen(false);
                      setScannerOpen(false);
                      setAdminOpen(true);
                    }}
                  >
                    <LayoutDashboard className="size-4" />
                    Admin
                  </Button>
                )}

                <Button
                  type="button"
                  variant="destructive"
                  size="sm"
                  onClick={handleLogout}
                >
                  <LogOut className="size-4" />
                  Logout
                </Button>
              </>
            ) : (
              <Button type="button" size="sm" onClick={openLogin}>
                <LogIn className="size-4" />
                Login / Register
              </Button>
            )}

            <ModeToggle />
          </div>
        </div>
        <div
          aria-hidden="true"
          className="js-scroll-progress h-[2px] w-full origin-left scale-x-0 bg-gradient-to-r from-indigo-500 via-violet-500 to-fuchsia-500"
        />
      </header>

      {/* MAIN CONTENT */}
      <main className="mx-auto w-full max-w-6xl flex-1 space-y-12 px-4 py-8 sm:px-6">
        {/* HERO SECTION */}
        <section
          ref={heroRef}
          onMouseMove={handleHeroPointerMove}
          onMouseLeave={handleHeroPointerLeave}
          className="relative overflow-hidden rounded-2xl border bg-card px-6 py-12 shadow-sm sm:px-12 sm:py-16"
        >
          <div
            ref={heroSpotlightRef}
            aria-hidden="true"
            className="pointer-events-none absolute top-0 left-0 size-80 rounded-full bg-indigo-500/15 blur-3xl dark:bg-indigo-500/25"
          />
          <div className="relative flex items-center justify-between gap-8">
            <div className="max-w-xl space-y-5">
              <Badge
                variant="secondary"
                className="js-hero-stagger gap-1.5 px-3 py-1 text-[11px]"
              >
                <Sparkles className="size-3.5" />
                LIVE EXPERIENCES, UNFORGETTABLE MOMENTS
              </Badge>

              <h1 className="js-hero-stagger text-4xl font-extrabold tracking-tight sm:text-5xl">
                Don&apos;t just watch.
                <br />
                <span className="text-indigo-600 dark:text-indigo-400">
                  Be there.
                </span>
              </h1>

              <p className="js-hero-stagger text-base leading-relaxed text-muted-foreground sm:text-lg">
                Discover concerts, movies, sports, comedy and more. Find your
                next unforgettable experience with real-time seat locking and
                instant QR passes.
              </p>

              <div className="js-hero-stagger flex flex-wrap items-center gap-3 pt-1">
                <Button
                  nativeButton={false}
                  size="lg"
                  render={<a href="#events" />}
                >
                  Explore Events
                  <ArrowRight className="size-4" />
                </Button>
              </div>
            </div>

            <div
              ref={heroEmblemRef}
              className="js-wheel-emblem hidden text-muted-foreground/20 will-change-transform md:block"
              aria-hidden="true"
            >
              <Ticket className="size-40 rotate-12 stroke-[0.75]" />
            </div>
          </div>
        </section>

        {/* EVENTS SECTION */}
        <section id="events" ref={eventsSectionRef} className="space-y-6">
          <div className="flex flex-wrap items-end justify-between gap-4">
            <div className="space-y-1">
              <span className="text-xs font-semibold tracking-widest text-muted-foreground uppercase">
                Explore What&apos;s Happening
              </span>
              <h2 className="text-2xl font-bold tracking-tight sm:text-3xl">
                Upcoming Events
              </h2>
              <p className="text-sm text-muted-foreground">
                Find something worth looking forward to.
              </p>
            </div>

            <Badge variant="outline" className="h-7 px-3 text-xs">
              {filteredEvents.length} events
            </Badge>
          </div>

          {/* SEARCH AND FILTER BAR */}
          <div className="flex flex-col gap-3 md:flex-row md:items-center md:justify-between">
            <div className="relative w-full md:max-w-sm">
              <Search className="pointer-events-none absolute top-1/2 left-3 size-4 -translate-y-1/2 text-muted-foreground" />
              <Input
                type="search"
                placeholder="Search events, cities, venues..."
                className="h-9 pl-9"
                value={search}
                onChange={(e) => setSearch(e.target.value)}
                aria-label="Search events"
              />
            </div>

            <Tabs value={category} onValueChange={setCategory}>
              <TabsList className="flex h-auto flex-wrap justify-start gap-1">
                {categories.map((item) => (
                  <TabsTrigger key={item} value={item} className="text-xs">
                    {item === "ALL" ? "All Events" : item}
                  </TabsTrigger>
                ))}
              </TabsList>
            </Tabs>
          </div>

          {/* LOADING STATE */}
          {loading && (
            <div
              className="grid gap-6 sm:grid-cols-2 lg:grid-cols-3"
              role="status"
            >
              <Skeleton className="h-80 w-full rounded-xl" />
              <Skeleton className="h-80 w-full rounded-xl" />
              <Skeleton className="h-80 w-full rounded-xl" />
            </div>
          )}

          {/* ERROR STATE */}
          {error && (
            <Alert variant="destructive">
              <AlertCircle className="size-4" />
              <AlertTitle>Unable to fetch events</AlertTitle>
              <AlertDescription>
                {error} Make sure Spring Boot is running.
              </AlertDescription>
            </Alert>
          )}

          {/* EMPTY STATE */}
          {!loading && !error && filteredEvents.length === 0 && (
            <Card className="border-dashed text-center">
              <CardContent className="flex flex-col items-center gap-2 py-12">
                <Ticket className="size-10 text-muted-foreground" />
                <h3 className="text-lg font-semibold">No events found</h3>
                <p className="text-sm text-muted-foreground">
                  Try another category or search term.
                </p>
              </CardContent>
            </Card>
          )}

          {/* EVENT GRID */}
          {!loading && !error && filteredEvents.length > 0 && (
            <div className="grid gap-6 sm:grid-cols-2 lg:grid-cols-3">
              {filteredEvents.map((event) => (
                <Card
                  key={event.id}
                  onMouseMove={(e) =>
                    applyPointerTilt(e.currentTarget, e.clientX, e.clientY, 5)
                  }
                  onMouseLeave={(e) => resetPointerTilt(e.currentTarget)}
                  className="js-event-card group/event flex flex-col overflow-hidden pt-0 transition-shadow will-change-transform hover:shadow-lg"
                >
                  <div
                    className={`relative flex h-44 items-center justify-center overflow-hidden bg-gradient-to-br ${categoryGradient(
                      event.category,
                    )}`}
                  >
                    {event.posterUrl ? (
                      <img
                        src={event.posterUrl}
                        alt={event.title}
                        className="absolute inset-0 size-full object-cover opacity-75 transition-transform duration-500 group-hover/event:scale-105"
                      />
                    ) : (
                      <Ticket className="size-16 text-white/40 stroke-[1] transition-transform duration-500 group-hover/event:scale-110 group-hover/event:rotate-6" />
                    )}
                    <Badge
                      variant="secondary"
                      className="absolute top-3 left-3 bg-background/90 text-foreground backdrop-blur-xs"
                    >
                      {event.category}
                    </Badge>
                  </div>

                  <CardHeader className="pb-2">
                    <div className="flex items-center gap-1.5 text-xs font-medium text-muted-foreground">
                      <CalendarDays className="size-3.5" />
                      {formatDate(event.startTime)}
                    </div>
                    <CardTitle className="line-clamp-1 text-lg">
                      {event.title}
                    </CardTitle>
                    <CardDescription className="flex items-center gap-1.5 text-xs">
                      <MapPin className="size-3.5 shrink-0" />
                      <span className="truncate">
                        {event.venueName}, {event.city}
                      </span>
                    </CardDescription>
                  </CardHeader>

                  <CardFooter className="mt-auto py-3">
                    <Button
                      type="button"
                      className="w-full"
                      onClick={() => openEvent(event)}
                    >
                      View Details
                      <ArrowRight className="size-4 transition-transform duration-200 group-hover/event:translate-x-0.5" />
                    </Button>
                  </CardFooter>
                </Card>
              ))}
            </div>
          )}
        </section>
      </main>

      {/* FOOTER */}
      <footer className="border-t bg-muted/30">
        <div className="mx-auto flex max-w-6xl flex-wrap items-center justify-between gap-2 px-4 py-6 text-xs text-muted-foreground sm:px-6">
          <span>FlashTix © {new Date().getFullYear()}</span>
          <span>Built with React + Spring Boot + shadcn/ui + GSAP</span>
        </div>
      </footer>

      {/* EVENT DETAILS MODAL */}
      <Dialog
        open={selectedEvent !== null}
        onOpenChange={(open) => {
          if (!open) closeEvent();
        }}
      >
        <DialogContent className="flex max-h-[92vh] flex-col gap-0 overflow-hidden p-0 sm:max-w-3xl">
          {selectedEvent && (
            <>
              <DialogHeader className="border-b px-6 py-5">
                <Badge variant="outline" className="w-fit text-[10px]">
                  {selectedEvent.category}
                </Badge>
                <DialogTitle
                  id="event-modal-title"
                  className="text-2xl font-bold"
                >
                  {selectedEvent.title}
                </DialogTitle>
                <DialogDescription>
                  {selectedEvent.description ||
                    "Discover this upcoming experience."}
                </DialogDescription>
              </DialogHeader>

              <ScrollArea className="max-h-[75vh] flex-1 px-6 py-5">
                <div className="space-y-5">
                  <div className="flex flex-wrap gap-3 text-xs text-muted-foreground">
                    <Badge variant="secondary" className="gap-1.5 font-normal">
                      <CalendarDays className="size-3.5" />
                      {formatDate(selectedEvent.startTime)}
                    </Badge>
                    <Badge variant="secondary" className="gap-1.5 font-normal">
                      <Clock3 className="size-3.5" />
                      {formatTime(selectedEvent.startTime)} IST
                    </Badge>
                    <Badge variant="secondary" className="gap-1.5 font-normal">
                      <MapPin className="size-3.5" />
                      {selectedEvent.venueName}, {selectedEvent.city}
                    </Badge>
                  </div>

                  <Separator />

                  <EventBookingPanel
                    key={selectedEvent.id}
                    eventId={selectedEvent.id}
                    onRequireAuth={openLogin}
                    onViewTickets={(reservationId) =>
                      openTicketsForReservation(reservationId)
                    }
                  />
                </div>
              </ScrollArea>
            </>
          )}
        </DialogContent>
      </Dialog>

      {/* AUTH MODAL */}
      {authModalOpen && (
        <AuthModal
          key={initialResetToken ?? "auth"}
          initialResetToken={initialResetToken}
          onClose={closeLogin}
        />
      )}

      {/* MY BOOKINGS MODAL */}
      {myBookingsOpen && isAuthenticated && (
        <MyBookings
          onClose={() => setMyBookingsOpen(false)}
          onViewTickets={(reservationId) =>
            openTicketsForReservation(reservationId)
          }
        />
      )}

      {/* MY TICKETS MODAL */}
      {myTicketsOpen && isAuthenticated && (
        <MyTickets
          key={ticketReservationFilter ?? "all"}
          initialReservationId={ticketReservationFilter}
          onClose={() => {
            setMyTicketsOpen(false);
            setTicketReservationFilter(null);
          }}
        />
      )}

      {/* GATE TICKET SCANNER MODAL */}
      {scannerOpen && canScanTickets && (
        <TicketScanner onClose={() => setScannerOpen(false)} />
      )}

      {/* ADMIN DASHBOARD MODAL */}
      {adminOpen && isAdmin && (
        <AdminDashboard
          onClose={() => setAdminOpen(false)}
          onCatalogChanged={() => setCatalogRefreshKey((k) => k + 1)}
        />
      )}
    </div>
  );
}

export default App;
