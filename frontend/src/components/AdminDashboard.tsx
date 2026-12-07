import { useEffect, useState, type ChangeEvent, type FormEvent } from "react";
import { toast } from "sonner";
import {
  AlertCircle,
  BarChart3,
  CalendarDays,
  CheckCircle2,
  Edit3,
  Plus,
  RefreshCw,
  Search,
  ShieldCheck,
  Ticket,
  Trash2,
  UserPlus,
  Users,
  X,
} from "lucide-react";

import { Alert, AlertDescription } from "@/components/ui/alert";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import {
  Card,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from "@/components/ui/card";
import { Checkbox } from "@/components/ui/checkbox";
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
import { Skeleton } from "@/components/ui/skeleton";
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { Textarea } from "@/components/ui/textarea";
import { extractApiError, toFriendlyError } from "@/lib/apiError";
import { useAuth } from "../context/AuthContext";

type AdminTab = "revenue" | "events" | "shows" | "bookings" | "users";

interface StaffAssignment {
  assignmentId: string;
  venueId: number;
  venueName: string;
  eventId: number | null;
  eventTitle: string | null;
}

interface AdminUserItem {
  userId: string;
  fullName: string;
  email: string;
  role: string;
  enabled: boolean;
  createdAt: string;
  staffAssignments: StaffAssignment[];
}

interface AdminEvent {
  id: number;
  title: string;
  description: string | null;
  category: string;
  startTime: string;
  venueName: string;
  city: string;
  posterUrl: string | null;
  active: boolean;
  createdAt: string;
}

interface AdminVenue {
  id: number;
  name: string;
  city: string;
  address: string | null;
  totalSeats: number;
}

interface AdminShow {
  showId: number;
  eventId: number;
  eventTitle: string;
  venueId: number;
  venueName: string;
  city: string;
  startTime: string;
  status: string;
  totalSeats: number;
  availableSeats: number;
  heldSeats: number;
  bookedSeats: number;
  ticketPrice: number;
}

interface AdminBooking {
  reservationId: string;
  status: string;
  totalPrice: number;
  seatCount: number;
  expiresAt: string;
  createdAt: string;
  userId: string | null;
  userFullName: string | null;
  userEmail: string | null;
  showId: number;
  showStartTime: string;
  eventId: number;
  eventTitle: string;
  venueName: string;
  paymentStatus: string | null;
  ticketCount: number;
}

interface EventPerformance {
  eventId: number;
  eventTitle: string;
  category: string;
  active: boolean;
  showCount: number;
  confirmedBookings: number;
  confirmedTickets: number;
  revenueCollectedInr: number;
  pendingPaymentsCount: number;
}

interface RevenueReport {
  totalBookings: number;
  heldBookings: number;
  confirmedBookings: number;
  cancelledBookings: number;
  expiredBookings: number;
  totalConfirmedTickets: number;
  checkedInTickets: number;
  revenueCollectedInr: number;
  pendingPaymentsCount: number;
  pendingPaymentsAmountInr: number;
  failedPaymentsCount: number;
  openCompensationCasesCount: number;
  totalCompensationCasesCount: number;
  eventPerformance: EventPerformance[];
}

interface AdminDashboardProps {
  onClose: () => void;
  onCatalogChanged?: () => void;
}

const CATEGORIES = ["CONCERT", "MOVIE", "SPORTS", "COMEDY", "THEATRE"];

function formatInr(value: number) {
  return new Intl.NumberFormat("en-IN", {
    style: "currency",
    currency: "INR",
    maximumFractionDigits: 2,
  }).format(value);
}

function formatDate(value: string) {
  return new Intl.DateTimeFormat("en-IN", {
    dateStyle: "medium",
    timeStyle: "short",
    timeZone: "Asia/Kolkata",
  }).format(new Date(value));
}

function toDatetimeLocalValue(isoString: string) {
  const date = new Date(isoString);
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(
    date.getDate(),
  )}T${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

function roleBadgeClasses(role: string) {
  switch (role) {
    case "ADMIN":
      return "border-indigo-500/40 bg-indigo-500/10 text-indigo-700 dark:text-indigo-300";
    case "STAFF":
      return "border-amber-500/40 bg-amber-500/10 text-amber-700 dark:text-amber-300";
    default:
      return "border-border bg-muted text-muted-foreground";
  }
}

async function fetchDashboardSnapshot(accessToken: string) {
  const headers = { Authorization: `Bearer ${accessToken}` };

  const [revRes, evRes, venRes, showRes, userRes] = await Promise.all([
    fetch("/api/admin/reports/revenue", { headers }),
    fetch("/api/admin/events", { headers }),
    fetch("/api/admin/venues", { headers }),
    fetch("/api/admin/shows", { headers }),
    fetch("/api/admin/users", { headers }),
  ]);

  if (!revRes.ok) throw new Error(await extractApiError(revRes, "admin"));
  if (!evRes.ok) throw new Error(await extractApiError(evRes, "admin"));
  if (!venRes.ok) throw new Error(await extractApiError(venRes, "admin"));
  if (!showRes.ok) throw new Error(await extractApiError(showRes, "admin"));
  if (!userRes.ok) throw new Error(await extractApiError(userRes, "admin"));

  const [report, events, venues, shows, adminUsers] = (await Promise.all([
    revRes.json(),
    evRes.json(),
    venRes.json(),
    showRes.json(),
    userRes.json(),
  ])) as [
    RevenueReport,
    AdminEvent[],
    AdminVenue[],
    AdminShow[],
    AdminUserItem[],
  ];

  return { report, events, venues, shows, adminUsers };
}

async function fetchAdminBookings(
  accessToken: string,
  status: string,
  eventId: string,
  query: string,
): Promise<AdminBooking[]> {
  const params = new URLSearchParams();
  if (status !== "ALL") params.set("status", status);
  if (eventId && eventId !== "__ALL__") params.set("eventId", eventId);
  if (query.trim()) params.set("q", query.trim());

  const qs = params.toString();
  const res = await fetch(`/api/admin/bookings${qs ? `?${qs}` : ""}`, {
    headers: { Authorization: `Bearer ${accessToken}` },
  });
  if (!res.ok) {
    throw new Error(await extractApiError(res, "admin"));
  }
  return (await res.json()) as AdminBooking[];
}

export default function AdminDashboard({
  onClose,
  onCatalogChanged,
}: AdminDashboardProps) {
  const { user, accessToken } = useAuth();

  const [tab, setTab] = useState<AdminTab>("revenue");
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const [report, setReport] = useState<RevenueReport | null>(null);
  const [events, setEvents] = useState<AdminEvent[]>([]);
  const [venues, setVenues] = useState<AdminVenue[]>([]);
  const [shows, setShows] = useState<AdminShow[]>([]);
  const [bookings, setBookings] = useState<AdminBooking[]>([]);
  const [adminUsers, setAdminUsers] = useState<AdminUserItem[]>([]);

  // User creation & role state
  const [newUserName, setNewUserName] = useState("");
  const [newUserEmail, setNewUserEmail] = useState("");
  const [newUserPassword, setNewUserPassword] = useState("");
  const [newUserRole, setNewUserRole] = useState("USER");
  const [newUserVenueId, setNewUserVenueId] = useState("__NONE__");
  const [editingUserId, setEditingUserId] = useState<string | null>(null);
  const [editUserRole, setEditUserRole] = useState("USER");
  const [editUserEnabled, setEditUserEnabled] = useState(true);
  const [editUserVenueId, setEditUserVenueId] = useState("__NONE__");
  const [resettingPasswordUserId, setResettingPasswordUserId] = useState<
    string | null
  >(null);
  const [newUserPasswordInput, setNewUserPasswordInput] = useState("");

  // Event form state
  const [editingEventId, setEditingEventId] = useState<number | null>(null);
  const [evTitle, setEvTitle] = useState("");
  const [evCategory, setEvCategory] = useState("CONCERT");
  const [evStartTime, setEvStartTime] = useState("");
  const [evVenueName, setEvVenueName] = useState("");
  const [evCity, setEvCity] = useState("");
  const [evDescription, setEvDescription] = useState("");
  const [evPosterUrl, setEvPosterUrl] = useState("");
  const [evActive, setEvActive] = useState(true);

  // Venue form state
  const [venName, setVenName] = useState("");
  const [venCity, setVenCity] = useState("");
  const [venAddress, setVenAddress] = useState("");
  const [venRows, setVenRows] = useState("5");
  const [venSeatsPerRow, setVenSeatsPerRow] = useState("10");

  // Show form state
  const [showEventId, setShowEventId] = useState("");
  const [showVenueId, setShowVenueId] = useState("");
  const [showStartTime, setShowStartTime] = useState("");
  const [showPrice, setShowPrice] = useState("499.00");

  // Show inline edit state
  const [editingShowId, setEditingShowId] = useState<number | null>(null);
  const [editShowStatus, setEditShowStatus] = useState("SCHEDULED");
  const [editShowPrice, setEditShowPrice] = useState("");
  const [editShowTime, setEditShowTime] = useState("");

  // Bookings filter state
  const [bookingStatus, setBookingStatus] = useState("ALL");
  const [bookingEventId, setBookingEventId] = useState("__ALL__");
  const [bookingQuery, setBookingQuery] = useState("");

  useEffect(() => {
    if (!accessToken) {
      return;
    }
    let active = true;

    async function load() {
      try {
        const [snap, initialBookings] = await Promise.all([
          fetchDashboardSnapshot(accessToken!),
          fetchAdminBookings(accessToken!, "ALL", "__ALL__", ""),
        ]);
        if (!active) return;
        setReport(snap.report);
        setEvents(snap.events);
        setVenues(snap.venues);
        setShows(snap.shows);
        setAdminUsers(snap.adminUsers);
        setBookings(initialBookings);
        if (snap.events.length > 0) {
          setShowEventId(String(snap.events[0].id));
        }
        if (snap.venues.length > 0) {
          setShowVenueId(String(snap.venues[0].id));
        }
        setError(null);
      } catch (err) {
        if (active) {
          const msg = toFriendlyError(
            err,
            "Failed to load the admin dashboard right now.",
          );
          setError(msg);
          toast.error(msg);
        }
      } finally {
        if (active) {
          setLoading(false);
        }
      }
    }

    void load();
    return () => {
      active = false;
    };
  }, [accessToken]);

  async function reloadAll() {
    if (!accessToken) return;
    setBusy(true);
    setError(null);
    try {
      const [snap, nextBookings] = await Promise.all([
        fetchDashboardSnapshot(accessToken),
        fetchAdminBookings(
          accessToken,
          bookingStatus,
          bookingEventId,
          bookingQuery,
        ),
      ]);
      setReport(snap.report);
      setEvents(snap.events);
      setVenues(snap.venues);
      setShows(snap.shows);
      setAdminUsers(snap.adminUsers);
      setBookings(nextBookings);
    } catch (err) {
      const msg = toFriendlyError(err, "Unable to refresh dashboard.");
      setError(msg);
      toast.error(msg);
    } finally {
      setBusy(false);
    }
  }

  async function searchBookings(e: FormEvent) {
    e.preventDefault();
    if (!accessToken) return;
    setBusy(true);
    setError(null);
    try {
      const rows = await fetchAdminBookings(
        accessToken,
        bookingStatus,
        bookingEventId,
        bookingQuery,
      );
      setBookings(rows);
    } catch (err) {
      const msg = toFriendlyError(err, "Booking search failed.");
      setError(msg);
      toast.error(msg);
    } finally {
      setBusy(false);
    }
  }

  function resetEventForm() {
    setEditingEventId(null);
    setEvTitle("");
    setEvCategory("CONCERT");
    setEvStartTime("");
    setEvVenueName("");
    setEvCity("");
    setEvDescription("");
    setEvPosterUrl("");
    setEvActive(true);
  }

  function startEditEvent(ev: AdminEvent) {
    setEditingEventId(ev.id);
    setEvTitle(ev.title);
    setEvCategory(ev.category);
    setEvStartTime(toDatetimeLocalValue(ev.startTime));
    setEvVenueName(ev.venueName);
    setEvCity(ev.city);
    setEvDescription(ev.description ?? "");
    setEvPosterUrl(ev.posterUrl ?? "");
    setEvActive(ev.active);
    setTab("events");
  }

  function handlePosterFile(e: ChangeEvent<HTMLInputElement>) {
    const file = e.target.files?.[0];
    if (!file) return;
    if (file.size > 300 * 1024) {
      const msg = "Poster image must be 300 KB or smaller.";
      setError(msg);
      toast.error(msg);
      return;
    }
    const reader = new FileReader();
    reader.onload = () => {
      if (typeof reader.result === "string") {
        setEvPosterUrl(reader.result);
      }
    };
    reader.readAsDataURL(file);
  }

  async function submitEventForm(e: FormEvent) {
    e.preventDefault();
    if (!accessToken || !evStartTime) return;

    setBusy(true);
    setError(null);
    setNotice(null);

    try {
      const isoStart = new Date(evStartTime).toISOString();
      const payload = {
        title: evTitle,
        description: evDescription,
        category: evCategory,
        startTime: isoStart,
        venueName: evVenueName,
        city: evCity,
        posterUrl: evPosterUrl || null,
        active: evActive,
      };

      const url = editingEventId
        ? `/api/admin/events/${editingEventId}`
        : "/api/admin/events";
      const method = editingEventId ? "PUT" : "POST";

      const res = await fetch(url, {
        method,
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${accessToken}`,
        },
        body: JSON.stringify(payload),
      });

      if (!res.ok) throw new Error(await extractApiError(res, "admin"));

      const msg = editingEventId
        ? "Event updated successfully."
        : "Event created successfully.";
      setNotice(msg);
      toast.success(msg);
      resetEventForm();
      await reloadAll();
      onCatalogChanged?.();
    } catch (err) {
      const msg = toFriendlyError(err, "Could not save event.");
      setError(msg);
      toast.error(msg);
    } finally {
      setBusy(false);
    }
  }

  async function deleteOrDeactivateEvent(eventId: number) {
    if (!accessToken) return;
    setBusy(true);
    setError(null);
    setNotice(null);

    try {
      const res = await fetch(`/api/admin/events/${eventId}`, {
        method: "DELETE",
        headers: { Authorization: `Bearer ${accessToken}` },
      });
      if (!res.ok) throw new Error(await extractApiError(res, "admin"));
      const outcome = (await res.json()) as {
        deleted: boolean;
        deactivated: boolean;
      };
      const msg = outcome.deleted
        ? "Event deleted."
        : "Event has existing shows and was deactivated.";
      setNotice(msg);
      toast.success(msg);
      await reloadAll();
      onCatalogChanged?.();
    } catch (err) {
      const msg = toFriendlyError(err, "Could not remove event.");
      setError(msg);
      toast.error(msg);
    } finally {
      setBusy(false);
    }
  }

  async function submitVenueForm(e: FormEvent) {
    e.preventDefault();
    if (!accessToken) return;
    setBusy(true);
    setError(null);
    setNotice(null);

    try {
      const res = await fetch("/api/admin/venues", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${accessToken}`,
        },
        body: JSON.stringify({
          name: venName,
          city: venCity,
          address: venAddress || null,
          rows: Number(venRows),
          seatsPerRow: Number(venSeatsPerRow),
        }),
      });
      if (!res.ok) throw new Error(await extractApiError(res, "admin"));
      setVenName("");
      setVenCity("");
      setVenAddress("");
      const msg = "Venue created with seat inventory.";
      setNotice(msg);
      toast.success(msg);
      await reloadAll();
    } catch (err) {
      const msg = toFriendlyError(err, "Could not create venue.");
      setError(msg);
      toast.error(msg);
    } finally {
      setBusy(false);
    }
  }

  async function submitShowForm(e: FormEvent) {
    e.preventDefault();
    if (!accessToken || !showEventId || !showVenueId || !showStartTime) return;
    setBusy(true);
    setError(null);
    setNotice(null);

    try {
      const res = await fetch("/api/admin/shows", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${accessToken}`,
        },
        body: JSON.stringify({
          eventId: Number(showEventId),
          venueId: Number(showVenueId),
          startTime: new Date(showStartTime).toISOString(),
          ticketPrice: Number(showPrice),
        }),
      });
      if (!res.ok) throw new Error(await extractApiError(res, "admin"));
      setShowStartTime("");
      const msg = "Showtime scheduled with seat inventory.";
      setNotice(msg);
      toast.success(msg);
      await reloadAll();
      onCatalogChanged?.();
    } catch (err) {
      const msg = toFriendlyError(err, "Could not create showtime.");
      setError(msg);
      toast.error(msg);
    } finally {
      setBusy(false);
    }
  }

  function startEditShow(show: AdminShow) {
    setEditingShowId(show.showId);
    setEditShowStatus(show.status);
    setEditShowPrice(String(show.ticketPrice));
    setEditShowTime(toDatetimeLocalValue(show.startTime));
  }

  async function saveShowUpdate(showId: number) {
    if (!accessToken) return;
    setBusy(true);
    setError(null);
    setNotice(null);

    try {
      const res = await fetch(`/api/admin/shows/${showId}`, {
        method: "PUT",
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${accessToken}`,
        },
        body: JSON.stringify({
          startTime: editShowTime ? new Date(editShowTime).toISOString() : null,
          status: editShowStatus,
          ticketPrice: editShowPrice ? Number(editShowPrice) : null,
        }),
      });
      if (!res.ok) throw new Error(await extractApiError(res, "admin"));
      setEditingShowId(null);
      const msg = "Showtime updated (unsold seats repriced).";
      setNotice(msg);
      toast.success(msg);
      await reloadAll();
      onCatalogChanged?.();
    } catch (err) {
      const msg = toFriendlyError(err, "Could not update showtime.");
      setError(msg);
      toast.error(msg);
    } finally {
      setBusy(false);
    }
  }

  async function submitCreateUser(e: FormEvent) {
    e.preventDefault();
    if (!accessToken) return;
    setBusy(true);
    setError(null);
    setNotice(null);

    try {
      const res = await fetch("/api/admin/users", {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${accessToken}`,
        },
        body: JSON.stringify({
          fullName: newUserName,
          email: newUserEmail,
          password: newUserPassword,
          role: newUserRole,
          enabled: true,
          venueId:
            newUserRole === "STAFF" && newUserVenueId !== "__NONE__"
              ? Number(newUserVenueId)
              : null,
          eventId: null,
        }),
      });
      if (!res.ok) throw new Error(await extractApiError(res, "admin"));
      setNewUserName("");
      setNewUserEmail("");
      setNewUserPassword("");
      setNewUserRole("USER");
      setNewUserVenueId("__NONE__");
      const msg = "User account created.";
      setNotice(msg);
      toast.success(msg);
      await reloadAll();
    } catch (err) {
      const msg = toFriendlyError(err, "Could not create user.");
      setError(msg);
      toast.error(msg);
    } finally {
      setBusy(false);
    }
  }

  function startEditUser(target: AdminUserItem) {
    setResettingPasswordUserId(null);
    setNewUserPasswordInput("");
    setEditingUserId(target.userId);
    setEditUserRole(target.role);
    setEditUserEnabled(target.enabled);
    setEditUserVenueId("__NONE__");
  }

  function startResetUserPassword(target: AdminUserItem) {
    setEditingUserId(null);
    setResettingPasswordUserId(target.userId);
    setNewUserPasswordInput("");
  }

  async function saveUserPassword(targetUserId: string) {
    if (!accessToken) return;
    if (newUserPasswordInput.length < 8 || newUserPasswordInput.length > 72) {
      const msg = "New password must be between 8 and 72 characters.";
      setError(msg);
      toast.error(msg);
      return;
    }

    setBusy(true);
    setError(null);
    setNotice(null);

    try {
      const res = await fetch(`/api/admin/users/${targetUserId}/password`, {
        method: "PUT",
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${accessToken}`,
        },
        body: JSON.stringify({ newPassword: newUserPasswordInput }),
      });
      if (!res.ok) throw new Error(await extractApiError(res, "admin"));
      setResettingPasswordUserId(null);
      setNewUserPasswordInput("");
      const msg = "User password updated.";
      setNotice(msg);
      toast.success(msg);
    } catch (err) {
      const msg = toFriendlyError(err, "Could not update user password.");
      setError(msg);
      toast.error(msg);
    } finally {
      setBusy(false);
    }
  }

  async function saveUserRole(targetUserId: string) {
    if (!accessToken) return;
    setBusy(true);
    setError(null);
    setNotice(null);

    try {
      const res = await fetch(`/api/admin/users/${targetUserId}/role`, {
        method: "PUT",
        headers: {
          "Content-Type": "application/json",
          Authorization: `Bearer ${accessToken}`,
        },
        body: JSON.stringify({
          role: editUserRole,
          enabled: editUserEnabled,
          venueId:
            editUserRole === "STAFF" && editUserVenueId !== "__NONE__"
              ? Number(editUserVenueId)
              : null,
          eventId: null,
        }),
      });
      if (!res.ok) throw new Error(await extractApiError(res, "admin"));
      setEditingUserId(null);
      const msg = "User role updated.";
      setNotice(msg);
      toast.success(msg);
      await reloadAll();
    } catch (err) {
      const msg = toFriendlyError(err, "Could not update user role.");
      setError(msg);
      toast.error(msg);
    } finally {
      setBusy(false);
    }
  }

  async function removeStaffAssignment(assignmentId: string) {
    if (!accessToken) return;
    setBusy(true);
    setError(null);
    try {
      const res = await fetch(`/api/admin/users/assignments/${assignmentId}`, {
        method: "DELETE",
        headers: { Authorization: `Bearer ${accessToken}` },
      });
      if (!res.ok) throw new Error(await extractApiError(res, "admin"));
      toast.success("Venue assignment removed.");
      await reloadAll();
    } catch (err) {
      const msg = toFriendlyError(err, "Could not remove venue assignment.");
      setError(msg);
      toast.error(msg);
    } finally {
      setBusy(false);
    }
  }

  const selectedShowEvent = events.find((ev) => String(ev.id) === showEventId);
  const selectedShowVenue = venues.find((v) => String(v.id) === showVenueId);
  const selectedNewUserVenue = venues.find(
    (v) => String(v.id) === newUserVenueId,
  );
  const selectedEditUserVenue = venues.find(
    (v) => String(v.id) === editUserVenueId,
  );
  const selectedBookingEvent = events.find(
    (ev) => String(ev.id) === bookingEventId,
  );

  return (
    <Dialog
      open
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
    >
      <DialogContent className="flex max-h-[94vh] flex-col gap-0 overflow-hidden p-0 sm:max-w-6xl">
        <DialogHeader className="flex flex-row flex-wrap items-center justify-between gap-4 border-b px-6 py-4 pr-12">
          <div>
            <span className="inline-flex items-center gap-1.5 text-[11px] font-semibold tracking-widest text-primary uppercase">
              <ShieldCheck className="size-3.5" />
              Admin Operations · {user?.email}
            </span>
            <DialogTitle id="admin-dashboard-title" className="text-2xl font-bold">
              FlashTix Admin Dashboard
            </DialogTitle>
            <DialogDescription>
              Manage revenue, events, venues, showtimes, bookings, and user roles.
            </DialogDescription>
          </div>

          <Button
            type="button"
            variant="outline"
            size="sm"
            disabled={busy}
            onClick={() => void reloadAll()}
          >
            <RefreshCw className={`size-3.5 ${busy ? "animate-spin" : ""}`} />
            Refresh
          </Button>
        </DialogHeader>

        <Tabs
          value={tab}
          onValueChange={(value) => setTab(value as AdminTab)}
          className="flex min-h-0 flex-1 flex-col"
        >
          <div className="border-b bg-muted/30 px-6 py-2.5">
            <TabsList className="flex h-auto w-full flex-wrap justify-start gap-1">
              <TabsTrigger value="revenue" className="gap-1.5 text-xs">
                <BarChart3 className="size-3.5" /> Revenue &amp; Metrics
              </TabsTrigger>
              <TabsTrigger value="events" className="gap-1.5 text-xs">
                <CalendarDays className="size-3.5" /> Events ({events.length})
              </TabsTrigger>
              <TabsTrigger value="shows" className="gap-1.5 text-xs">
                <Ticket className="size-3.5" /> Shows &amp; Venues ({shows.length})
              </TabsTrigger>
              <TabsTrigger value="bookings" className="gap-1.5 text-xs">
                <Search className="size-3.5" /> Bookings ({bookings.length})
              </TabsTrigger>
              <TabsTrigger value="users" className="gap-1.5 text-xs">
                <Users className="size-3.5" /> Users &amp; Roles ({adminUsers.length})
              </TabsTrigger>
            </TabsList>
          </div>

          <ScrollArea className="max-h-[72vh] flex-1 px-6 py-5">
            <div className="space-y-4">
              {error && (
                <Alert variant="destructive">
                  <AlertCircle className="size-4" />
                  <AlertDescription>{error}</AlertDescription>
                </Alert>
              )}

              {notice && (
                <Alert
                  role="status"
                  className="border-emerald-500/40 bg-emerald-500/10 text-emerald-700 dark:text-emerald-300"
                >
                  <CheckCircle2 className="size-4" />
                  <AlertDescription className="text-emerald-700 dark:text-emerald-300">
                    {notice}
                  </AlertDescription>
                </Alert>
              )}

              {loading ? (
                <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
                  <Skeleton className="h-28 rounded-xl" />
                  <Skeleton className="h-28 rounded-xl" />
                  <Skeleton className="h-28 rounded-xl" />
                  <Skeleton className="h-28 rounded-xl" />
                </div>
              ) : (
                <>
                  {/* REVENUE TAB */}
                  <TabsContent value="revenue" className="mt-0 space-y-6">
                    {report && (
                      <>
                        <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
                          <Card>
                            <CardHeader className="pb-1">
                              <CardDescription>Revenue Collected</CardDescription>
                              <CardTitle className="text-2xl font-bold">
                                {formatInr(Number(report.revenueCollectedInr))}
                              </CardTitle>
                            </CardHeader>
                            <CardContent className="text-xs text-muted-foreground">
                              {report.confirmedBookings} confirmed bookings
                            </CardContent>
                          </Card>

                          <Card>
                            <CardHeader className="pb-1">
                              <CardDescription>Confirmed Tickets</CardDescription>
                              <CardTitle className="text-2xl font-bold">
                                {report.totalConfirmedTickets}
                              </CardTitle>
                            </CardHeader>
                            <CardContent className="text-xs text-muted-foreground">
                              {report.checkedInTickets} checked in at gate
                            </CardContent>
                          </Card>

                          <Card>
                            <CardHeader className="pb-1">
                              <CardDescription>Pending Payments</CardDescription>
                              <CardTitle className="text-2xl font-bold">
                                {report.pendingPaymentsCount}
                              </CardTitle>
                            </CardHeader>
                            <CardContent className="text-xs text-muted-foreground">
                              {formatInr(
                                Number(report.pendingPaymentsAmountInr),
                              )}
                            </CardContent>
                          </Card>

                          <Card>
                            <CardHeader className="pb-1">
                              <CardDescription>
                                Failed / Compensation
                              </CardDescription>
                              <CardTitle className="text-2xl font-bold">
                                {report.failedPaymentsCount} /{" "}
                                {report.openCompensationCasesCount} open
                              </CardTitle>
                            </CardHeader>
                            <CardContent className="text-xs text-muted-foreground">
                              {report.totalCompensationCasesCount} total
                              compensation cases
                            </CardContent>
                          </Card>
                        </div>

                        <div className="flex flex-wrap gap-2">
                          <Badge variant="secondary">
                            Total: {report.totalBookings}
                          </Badge>
                          <Badge variant="outline">
                            Held: {report.heldBookings}
                          </Badge>
                          <Badge variant="outline">
                            Confirmed: {report.confirmedBookings}
                          </Badge>
                          <Badge variant="outline">
                            Cancelled: {report.cancelledBookings}
                          </Badge>
                          <Badge variant="outline">
                            Expired: {report.expiredBookings}
                          </Badge>
                        </div>

                        <Card>
                          <CardHeader>
                            <CardTitle className="text-base">
                              Event-wise Performance
                            </CardTitle>
                          </CardHeader>
                          <CardContent>
                            <Table>
                              <TableHeader>
                                <TableRow>
                                  <TableHead>Event</TableHead>
                                  <TableHead>Category</TableHead>
                                  <TableHead>State</TableHead>
                                  <TableHead>Shows</TableHead>
                                  <TableHead>Confirmed</TableHead>
                                  <TableHead>Tickets</TableHead>
                                  <TableHead>Revenue</TableHead>
                                  <TableHead>Pending</TableHead>
                                </TableRow>
                              </TableHeader>
                              <TableBody>
                                {report.eventPerformance.map((row) => (
                                  <TableRow key={row.eventId}>
                                    <TableCell className="font-medium">
                                      {row.eventTitle}
                                    </TableCell>
                                    <TableCell>
                                      <Badge variant="outline">
                                        {row.category}
                                      </Badge>
                                    </TableCell>
                                    <TableCell>
                                      <Badge
                                        variant={
                                          row.active ? "secondary" : "outline"
                                        }
                                      >
                                        {row.active ? "Active" : "Inactive"}
                                      </Badge>
                                    </TableCell>
                                    <TableCell>{row.showCount}</TableCell>
                                    <TableCell>
                                      {row.confirmedBookings}
                                    </TableCell>
                                    <TableCell>
                                      {row.confirmedTickets}
                                    </TableCell>
                                    <TableCell className="font-medium">
                                      {formatInr(
                                        Number(row.revenueCollectedInr),
                                      )}
                                    </TableCell>
                                    <TableCell>
                                      {row.pendingPaymentsCount}
                                    </TableCell>
                                  </TableRow>
                                ))}
                              </TableBody>
                            </Table>
                          </CardContent>
                        </Card>
                      </>
                    )}
                  </TabsContent>

                  {/* EVENTS TAB */}
                  <TabsContent value="events" className="mt-0">
                    <div className="grid gap-6 lg:grid-cols-12">
                      <Card className="lg:col-span-5">
                        <CardHeader>
                          <CardTitle className="text-base">
                            {editingEventId
                              ? `Edit Event #${editingEventId}`
                              : "Create New Event"}
                          </CardTitle>
                        </CardHeader>
                        <CardContent>
                          <form
                            className="space-y-4"
                            onSubmit={submitEventForm}
                          >
                            <div className="space-y-1.5">
                              <Label htmlFor="ev-title">Title</Label>
                              <Input
                                id="ev-title"
                                required
                                value={evTitle}
                                onChange={(e) => setEvTitle(e.target.value)}
                                placeholder="Neon Echoes Live"
                              />
                            </div>

                            <div className="grid gap-3 sm:grid-cols-2">
                              <div className="space-y-1.5">
                                <Label>Category</Label>
                                <Select
                                  value={evCategory}
                                  onValueChange={(v) => {
                                    if (v) setEvCategory(v);
                                  }}
                                >
                                  <SelectTrigger className="w-full">
                                    <SelectValue>{evCategory}</SelectValue>
                                  </SelectTrigger>
                                  <SelectContent>
                                    {CATEGORIES.map((c) => (
                                      <SelectItem key={c} value={c}>
                                        {c}
                                      </SelectItem>
                                    ))}
                                  </SelectContent>
                                </Select>
                              </div>

                              <div className="space-y-1.5">
                                <Label htmlFor="ev-start">Start Time</Label>
                                <Input
                                  id="ev-start"
                                  type="datetime-local"
                                  required
                                  value={evStartTime}
                                  onChange={(e) =>
                                    setEvStartTime(e.target.value)
                                  }
                                />
                              </div>
                            </div>

                            <div className="grid gap-3 sm:grid-cols-2">
                              <div className="space-y-1.5">
                                <Label htmlFor="ev-venue">Venue Name</Label>
                                <Input
                                  id="ev-venue"
                                  required
                                  value={evVenueName}
                                  onChange={(e) =>
                                    setEvVenueName(e.target.value)
                                  }
                                  placeholder="Phoenix Arena"
                                />
                              </div>
                              <div className="space-y-1.5">
                                <Label htmlFor="ev-city">City</Label>
                                <Input
                                  id="ev-city"
                                  required
                                  value={evCity}
                                  onChange={(e) => setEvCity(e.target.value)}
                                  placeholder="Bengaluru"
                                />
                              </div>
                            </div>

                            <div className="space-y-1.5">
                              <Label htmlFor="ev-desc">Description</Label>
                              <Textarea
                                id="ev-desc"
                                rows={2}
                                value={evDescription}
                                onChange={(e) =>
                                  setEvDescription(e.target.value)
                                }
                                placeholder="Describe the event..."
                              />
                            </div>

                            <div className="space-y-2">
                              <Label htmlFor="ev-poster">
                                Poster URL (or upload image ≤ 300 KB)
                              </Label>
                              <Input
                                id="ev-poster"
                                value={evPosterUrl}
                                onChange={(e) => setEvPosterUrl(e.target.value)}
                                placeholder="https://... or upload below"
                              />
                              <Input
                                type="file"
                                accept="image/png,image/jpeg,image/webp"
                                onChange={handlePosterFile}
                              />
                            </div>

                            <div className="flex items-center gap-2">
                              <Checkbox
                                id="ev-active"
                                checked={evActive}
                                onCheckedChange={(checked) =>
                                  setEvActive(Boolean(checked))
                                }
                              />
                              <Label
                                htmlFor="ev-active"
                                className="cursor-pointer font-normal"
                              >
                                Active in public catalog
                              </Label>
                            </div>

                            <div className="flex flex-wrap gap-2">
                              <Button type="submit" disabled={busy}>
                                <Plus className="size-4" />
                                {editingEventId
                                  ? "Save Changes"
                                  : "Create Event"}
                              </Button>
                              {editingEventId && (
                                <Button
                                  type="button"
                                  variant="outline"
                                  onClick={resetEventForm}
                                >
                                  Cancel Edit
                                </Button>
                              )}
                            </div>
                          </form>
                        </CardContent>
                      </Card>

                      <Card className="lg:col-span-7">
                        <CardHeader>
                          <CardTitle className="text-base">All Events</CardTitle>
                        </CardHeader>
                        <CardContent className="space-y-3">
                          {events.map((ev) => (
                            <Card key={ev.id} size="sm">
                              <CardContent className="flex flex-wrap items-center justify-between gap-3 pt-3">
                                <div className="space-y-1">
                                  <div className="flex items-center gap-2">
                                    <Badge variant="outline">
                                      {ev.category}
                                    </Badge>
                                    <Badge
                                      variant={
                                        ev.active ? "secondary" : "outline"
                                      }
                                    >
                                      {ev.active ? "ACTIVE" : "INACTIVE"}
                                    </Badge>
                                  </div>
                                  <h4 className="font-semibold">{ev.title}</h4>
                                  <p className="text-xs text-muted-foreground">
                                    {ev.venueName}, {ev.city} ·{" "}
                                    {formatDate(ev.startTime)}
                                  </p>
                                </div>

                                <div className="flex items-center gap-2">
                                  <Button
                                    type="button"
                                    variant="outline"
                                    size="sm"
                                    onClick={() => startEditEvent(ev)}
                                  >
                                    <Edit3 className="size-3.5" /> Edit
                                  </Button>
                                  <Button
                                    type="button"
                                    variant="destructive"
                                    size="sm"
                                    disabled={busy}
                                    onClick={() =>
                                      void deleteOrDeactivateEvent(ev.id)
                                    }
                                  >
                                    <Trash2 className="size-3.5" /> Remove
                                  </Button>
                                </div>
                              </CardContent>
                            </Card>
                          ))}
                        </CardContent>
                      </Card>
                    </div>
                  </TabsContent>

                  {/* SHOWS & VENUES TAB */}
                  <TabsContent value="shows" className="mt-0 space-y-6">
                    <div className="grid gap-6 lg:grid-cols-2">
                      <Card>
                        <CardHeader>
                          <CardTitle className="text-base">
                            Schedule Showtime
                          </CardTitle>
                        </CardHeader>
                        <CardContent>
                          <form
                            className="space-y-4"
                            onSubmit={submitShowForm}
                          >
                            <div className="space-y-1.5">
                              <Label>Event</Label>
                              <Select
                                value={showEventId}
                                onValueChange={(v) => {
                                  if (v) setShowEventId(v);
                                }}
                              >
                                <SelectTrigger className="w-full">
                                  <SelectValue placeholder="Select event">
                                    {selectedShowEvent?.title}
                                  </SelectValue>
                                </SelectTrigger>
                                <SelectContent>
                                  {events.map((ev) => (
                                    <SelectItem
                                      key={ev.id}
                                      value={String(ev.id)}
                                    >
                                      {ev.title}
                                    </SelectItem>
                                  ))}
                                </SelectContent>
                              </Select>
                            </div>

                            <div className="space-y-1.5">
                              <Label>Venue</Label>
                              <Select
                                value={showVenueId}
                                onValueChange={(v) => {
                                  if (v) setShowVenueId(v);
                                }}
                              >
                                <SelectTrigger className="w-full">
                                  <SelectValue placeholder="Select venue">
                                    {selectedShowVenue
                                      ? `${selectedShowVenue.name} (${selectedShowVenue.city} · ${selectedShowVenue.totalSeats} seats)`
                                      : undefined}
                                  </SelectValue>
                                </SelectTrigger>
                                <SelectContent>
                                  {venues.map((v) => (
                                    <SelectItem key={v.id} value={String(v.id)}>
                                      {v.name} ({v.city} · {v.totalSeats} seats)
                                    </SelectItem>
                                  ))}
                                </SelectContent>
                              </Select>
                            </div>

                            <div className="grid gap-3 sm:grid-cols-2">
                              <div className="space-y-1.5">
                                <Label htmlFor="show-start">Start Time</Label>
                                <Input
                                  id="show-start"
                                  type="datetime-local"
                                  required
                                  value={showStartTime}
                                  onChange={(e) =>
                                    setShowStartTime(e.target.value)
                                  }
                                />
                              </div>
                              <div className="space-y-1.5">
                                <Label htmlFor="show-price">
                                  Ticket Price (INR)
                                </Label>
                                <Input
                                  id="show-price"
                                  type="number"
                                  step="0.01"
                                  min="0"
                                  required
                                  value={showPrice}
                                  onChange={(e) => setShowPrice(e.target.value)}
                                />
                              </div>
                            </div>

                            <Button type="submit" disabled={busy}>
                              <Plus className="size-4" /> Create Show
                            </Button>
                          </form>
                        </CardContent>
                      </Card>

                      <Card>
                        <CardHeader>
                          <CardTitle className="text-base">
                            Create Venue &amp; Seats
                          </CardTitle>
                        </CardHeader>
                        <CardContent>
                          <form
                            className="space-y-4"
                            onSubmit={submitVenueForm}
                          >
                            <div className="grid gap-3 sm:grid-cols-2">
                              <div className="space-y-1.5">
                                <Label htmlFor="ven-name">Venue Name</Label>
                                <Input
                                  id="ven-name"
                                  required
                                  value={venName}
                                  onChange={(e) => setVenName(e.target.value)}
                                  placeholder="IMAX Screen 1"
                                />
                              </div>
                              <div className="space-y-1.5">
                                <Label htmlFor="ven-city">City</Label>
                                <Input
                                  id="ven-city"
                                  required
                                  value={venCity}
                                  onChange={(e) => setVenCity(e.target.value)}
                                  placeholder="Mumbai"
                                />
                              </div>
                            </div>

                            <div className="space-y-1.5">
                              <Label htmlFor="ven-address">Address</Label>
                              <Input
                                id="ven-address"
                                value={venAddress}
                                onChange={(e) => setVenAddress(e.target.value)}
                                placeholder="Optional street address"
                              />
                            </div>

                            <div className="grid gap-3 sm:grid-cols-2">
                              <div className="space-y-1.5">
                                <Label htmlFor="ven-rows">Rows</Label>
                                <Input
                                  id="ven-rows"
                                  type="number"
                                  min="1"
                                  max="26"
                                  required
                                  value={venRows}
                                  onChange={(e) => setVenRows(e.target.value)}
                                />
                              </div>
                              <div className="space-y-1.5">
                                <Label htmlFor="ven-seats">Seats / Row</Label>
                                <Input
                                  id="ven-seats"
                                  type="number"
                                  min="1"
                                  max="50"
                                  required
                                  value={venSeatsPerRow}
                                  onChange={(e) =>
                                    setVenSeatsPerRow(e.target.value)
                                  }
                                />
                              </div>
                            </div>

                            <Button type="submit" disabled={busy}>
                              <Plus className="size-4" /> Create Venue
                            </Button>
                          </form>
                        </CardContent>
                      </Card>
                    </div>

                    <Card>
                      <CardHeader>
                        <CardTitle className="text-base">
                          Scheduled Shows
                        </CardTitle>
                      </CardHeader>
                      <CardContent>
                        <Table>
                          <TableHeader>
                            <TableRow>
                              <TableHead>ID</TableHead>
                              <TableHead>Event</TableHead>
                              <TableHead>Venue</TableHead>
                              <TableHead>Start Time</TableHead>
                              <TableHead>Status</TableHead>
                              <TableHead>Inventory</TableHead>
                              <TableHead>Price</TableHead>
                              <TableHead>Actions</TableHead>
                            </TableRow>
                          </TableHeader>
                          <TableBody>
                            {shows.map((s) => (
                              <TableRow key={s.showId}>
                                <TableCell className="font-mono">
                                  #{s.showId}
                                </TableCell>
                                <TableCell className="font-medium">
                                  {s.eventTitle}
                                </TableCell>
                                <TableCell>
                                  {s.venueName}, {s.city}
                                </TableCell>
                                <TableCell>
                                  {editingShowId === s.showId ? (
                                    <Input
                                      type="datetime-local"
                                      value={editShowTime}
                                      onChange={(e) =>
                                        setEditShowTime(e.target.value)
                                      }
                                    />
                                  ) : (
                                    formatDate(s.startTime)
                                  )}
                                </TableCell>
                                <TableCell>
                                  {editingShowId === s.showId ? (
                                    <Select
                                      value={editShowStatus}
                                      onValueChange={(v) => {
                                        if (v) setEditShowStatus(v);
                                      }}
                                    >
                                      <SelectTrigger className="w-36">
                                        <SelectValue>
                                          {editShowStatus}
                                        </SelectValue>
                                      </SelectTrigger>
                                      <SelectContent>
                                        <SelectItem value="SCHEDULED">
                                          SCHEDULED
                                        </SelectItem>
                                        <SelectItem value="CANCELLED">
                                          CANCELLED
                                        </SelectItem>
                                        <SelectItem value="COMPLETED">
                                          COMPLETED
                                        </SelectItem>
                                      </SelectContent>
                                    </Select>
                                  ) : (
                                    <Badge variant="outline">{s.status}</Badge>
                                  )}
                                </TableCell>
                                <TableCell className="text-xs text-muted-foreground">
                                  {s.bookedSeats} booked / {s.heldSeats} held /{" "}
                                  {s.totalSeats} total
                                </TableCell>
                                <TableCell>
                                  {editingShowId === s.showId ? (
                                    <Input
                                      type="number"
                                      step="0.01"
                                      min="0"
                                      className="w-24"
                                      value={editShowPrice}
                                      onChange={(e) =>
                                        setEditShowPrice(e.target.value)
                                      }
                                    />
                                  ) : (
                                    formatInr(Number(s.ticketPrice))
                                  )}
                                </TableCell>
                                <TableCell>
                                  {editingShowId === s.showId ? (
                                    <div className="flex gap-1.5">
                                      <Button
                                        type="button"
                                        size="xs"
                                        disabled={busy}
                                        onClick={() =>
                                          void saveShowUpdate(s.showId)
                                        }
                                      >
                                        Save
                                      </Button>
                                      <Button
                                        type="button"
                                        size="xs"
                                        variant="outline"
                                        onClick={() => setEditingShowId(null)}
                                      >
                                        Cancel
                                      </Button>
                                    </div>
                                  ) : (
                                    <Button
                                      type="button"
                                      size="xs"
                                      variant="outline"
                                      onClick={() => startEditShow(s)}
                                    >
                                      Edit
                                    </Button>
                                  )}
                                </TableCell>
                              </TableRow>
                            ))}
                          </TableBody>
                        </Table>
                      </CardContent>
                    </Card>
                  </TabsContent>

                  {/* BOOKINGS TAB */}
                  <TabsContent value="bookings" className="mt-0 space-y-4">
                    <form
                      className="grid gap-3 md:grid-cols-12"
                      onSubmit={searchBookings}
                    >
                      <div className="md:col-span-5">
                        <Input
                          value={bookingQuery}
                          onChange={(e) => setBookingQuery(e.target.value)}
                          placeholder="Search by booking ID, user email/name, or event..."
                        />
                      </div>

                      <div className="md:col-span-3">
                        <Select
                          value={bookingStatus}
                          onValueChange={(v) => {
                            if (v) setBookingStatus(v);
                          }}
                        >
                          <SelectTrigger className="w-full">
                            <SelectValue>
                              {bookingStatus === "ALL"
                                ? "All Statuses"
                                : bookingStatus}
                            </SelectValue>
                          </SelectTrigger>
                          <SelectContent>
                            <SelectItem value="ALL">All Statuses</SelectItem>
                            <SelectItem value="CONFIRMED">Confirmed</SelectItem>
                            <SelectItem value="HELD">Held</SelectItem>
                            <SelectItem value="CANCELLED">Cancelled</SelectItem>
                            <SelectItem value="EXPIRED">Expired</SelectItem>
                          </SelectContent>
                        </Select>
                      </div>

                      <div className="md:col-span-3">
                        <Select
                          value={bookingEventId}
                          onValueChange={(v) => {
                            if (v) setBookingEventId(v);
                          }}
                        >
                          <SelectTrigger className="w-full">
                            <SelectValue>
                              {bookingEventId === "__ALL__"
                                ? "All Events"
                                : selectedBookingEvent?.title ?? "All Events"}
                            </SelectValue>
                          </SelectTrigger>
                          <SelectContent>
                            <SelectItem value="__ALL__">All Events</SelectItem>
                            {events.map((ev) => (
                              <SelectItem key={ev.id} value={String(ev.id)}>
                                {ev.title}
                              </SelectItem>
                            ))}
                          </SelectContent>
                        </Select>
                      </div>

                      <Button
                        type="submit"
                        className="md:col-span-1"
                        disabled={busy}
                      >
                        <Search className="size-4" />
                        <span className="sr-only md:not-sr-only">Go</span>
                      </Button>
                    </form>

                    <Card>
                      <CardContent className="pt-4">
                        <Table>
                          <TableHeader>
                            <TableRow>
                              <TableHead>Reservation ID</TableHead>
                              <TableHead>Customer</TableHead>
                              <TableHead>Event / Show</TableHead>
                              <TableHead>Status</TableHead>
                              <TableHead>Seats</TableHead>
                              <TableHead>Total</TableHead>
                              <TableHead>Payment</TableHead>
                              <TableHead>Tickets</TableHead>
                            </TableRow>
                          </TableHeader>
                          <TableBody>
                            {bookings.map((b) => (
                              <TableRow key={b.reservationId}>
                                <TableCell>
                                  <code className="font-mono text-xs">
                                    {b.reservationId.slice(0, 8)}...
                                  </code>
                                </TableCell>
                                <TableCell>
                                  <div className="font-medium">
                                    {b.userFullName ?? "Guest"}
                                  </div>
                                  <div className="text-xs text-muted-foreground">
                                    {b.userEmail ?? "-"}
                                  </div>
                                </TableCell>
                                <TableCell>
                                  <div className="font-medium">
                                    {b.eventTitle}
                                  </div>
                                  <div className="text-xs text-muted-foreground">
                                    {formatDate(b.showStartTime)}
                                  </div>
                                </TableCell>
                                <TableCell>
                                  <Badge variant="outline">{b.status}</Badge>
                                </TableCell>
                                <TableCell>{b.seatCount}</TableCell>
                                <TableCell className="font-medium">
                                  {formatInr(Number(b.totalPrice))}
                                </TableCell>
                                <TableCell>{b.paymentStatus ?? "-"}</TableCell>
                                <TableCell>{b.ticketCount}</TableCell>
                              </TableRow>
                            ))}
                          </TableBody>
                        </Table>
                      </CardContent>
                    </Card>
                  </TabsContent>

                  {/* USERS & ROLES TAB */}
                  <TabsContent value="users" className="mt-0">
                    <div className="grid gap-6 lg:grid-cols-12">
                      <Card className="lg:col-span-4">
                        <CardHeader>
                          <CardTitle className="text-base">
                            Create User &amp; Assign Role
                          </CardTitle>
                        </CardHeader>
                        <CardContent>
                          <form
                            className="space-y-4"
                            onSubmit={submitCreateUser}
                          >
                            <div className="space-y-1.5">
                              <Label htmlFor="new-user-name">Full Name</Label>
                              <Input
                                id="new-user-name"
                                required
                                value={newUserName}
                                onChange={(e) => setNewUserName(e.target.value)}
                                placeholder="Gate Staff / Co-Admin"
                              />
                            </div>

                            <div className="space-y-1.5">
                              <Label htmlFor="new-user-email">Email</Label>
                              <Input
                                id="new-user-email"
                                type="email"
                                required
                                value={newUserEmail}
                                onChange={(e) =>
                                  setNewUserEmail(e.target.value)
                                }
                                placeholder="staff@flashtix.local"
                              />
                            </div>

                            <div className="space-y-1.5">
                              <Label htmlFor="new-user-pass">
                                Password (min 8 characters)
                              </Label>
                              <Input
                                id="new-user-pass"
                                type="password"
                                minLength={8}
                                required
                                value={newUserPassword}
                                onChange={(e) =>
                                  setNewUserPassword(e.target.value)
                                }
                                placeholder="Strong password"
                              />
                            </div>

                            <div className="space-y-1.5">
                              <Label>Role</Label>
                              <Select
                                value={newUserRole}
                                onValueChange={(v) => {
                                  if (v) setNewUserRole(v);
                                }}
                              >
                                <SelectTrigger className="w-full">
                                  <SelectValue>{newUserRole}</SelectValue>
                                </SelectTrigger>
                                <SelectContent>
                                  <SelectItem value="USER">USER</SelectItem>
                                  <SelectItem value="STAFF">STAFF</SelectItem>
                                  <SelectItem value="ADMIN">ADMIN</SelectItem>
                                </SelectContent>
                              </Select>
                            </div>

                            {newUserRole === "STAFF" && (
                              <div className="space-y-1.5">
                                <Label>Assign Venue (for Gate Scanner)</Label>
                                <Select
                                  value={newUserVenueId}
                                  onValueChange={(v) => {
                                    if (v) setNewUserVenueId(v);
                                  }}
                                >
                                  <SelectTrigger className="w-full">
                                    <SelectValue>
                                      {selectedNewUserVenue
                                        ? `${selectedNewUserVenue.name} (${selectedNewUserVenue.city})`
                                        : "Select venue (optional)"}
                                    </SelectValue>
                                  </SelectTrigger>
                                  <SelectContent>
                                    <SelectItem value="__NONE__">
                                      Select venue (optional)
                                    </SelectItem>
                                    {venues.map((v) => (
                                      <SelectItem
                                        key={v.id}
                                        value={String(v.id)}
                                      >
                                        {v.name} ({v.city})
                                      </SelectItem>
                                    ))}
                                  </SelectContent>
                                </Select>
                              </div>
                            )}

                            <Button
                              type="submit"
                              className="w-full"
                              disabled={busy}
                            >
                              <UserPlus className="size-4" /> Create User
                            </Button>
                          </form>
                        </CardContent>
                      </Card>

                      <Card className="lg:col-span-8">
                        <CardHeader>
                          <CardTitle className="text-base">
                            All Accounts ({adminUsers.length})
                          </CardTitle>
                        </CardHeader>
                        <CardContent>
                          <Table>
                            <TableHeader>
                              <TableRow>
                                <TableHead>User</TableHead>
                                <TableHead>Role</TableHead>
                                <TableHead>Status</TableHead>
                                <TableHead>Venue Access</TableHead>
                                <TableHead>Actions</TableHead>
                              </TableRow>
                            </TableHeader>
                            <TableBody>
                              {adminUsers.map((u) => {
                                const isEditing = editingUserId === u.userId;
                                const isSelf = user?.userId === u.userId;
                                return (
                                  <TableRow key={u.userId}>
                                    <TableCell>
                                      <div className="font-medium">
                                        {u.fullName}
                                        {isSelf ? " (You)" : ""}
                                      </div>
                                      <div className="text-xs text-muted-foreground">
                                        {u.email}
                                      </div>
                                    </TableCell>

                                    <TableCell>
                                      {isEditing ? (
                                        <Select
                                          value={editUserRole}
                                          disabled={isSelf}
                                          onValueChange={(v) => {
                                            if (v) setEditUserRole(v);
                                          }}
                                        >
                                          <SelectTrigger className="w-28">
                                            <SelectValue>
                                              {editUserRole}
                                            </SelectValue>
                                          </SelectTrigger>
                                          <SelectContent>
                                            <SelectItem value="USER">
                                              USER
                                            </SelectItem>
                                            <SelectItem value="STAFF">
                                              STAFF
                                            </SelectItem>
                                            <SelectItem value="ADMIN">
                                              ADMIN
                                            </SelectItem>
                                          </SelectContent>
                                        </Select>
                                      ) : (
                                        <Badge
                                          variant="outline"
                                          className={roleBadgeClasses(u.role)}
                                        >
                                          {u.role}
                                        </Badge>
                                      )}
                                    </TableCell>

                                    <TableCell>
                                      {isEditing ? (
                                        <div className="flex items-center gap-2">
                                          <Checkbox
                                            id={`enabled-${u.userId}`}
                                            disabled={isSelf}
                                            checked={editUserEnabled}
                                            onCheckedChange={(checked) =>
                                              setEditUserEnabled(
                                                Boolean(checked),
                                              )
                                            }
                                          />
                                          <Label
                                            htmlFor={`enabled-${u.userId}`}
                                            className="text-xs font-normal"
                                          >
                                            Enabled
                                          </Label>
                                        </div>
                                      ) : (
                                        <Badge
                                          variant={
                                            u.enabled
                                              ? "secondary"
                                              : "destructive"
                                          }
                                        >
                                          {u.enabled ? "Active" : "Disabled"}
                                        </Badge>
                                      )}
                                    </TableCell>

                                    <TableCell>
                                      <div className="space-y-1.5">
                                        {isEditing &&
                                          editUserRole === "STAFF" && (
                                            <Select
                                              value={editUserVenueId}
                                              onValueChange={(v) => {
                                                if (v) setEditUserVenueId(v);
                                              }}
                                            >
                                              <SelectTrigger className="w-36">
                                                <SelectValue>
                                                  {selectedEditUserVenue
                                                    ? selectedEditUserVenue.name
                                                    : "+ Add venue"}
                                                </SelectValue>
                                              </SelectTrigger>
                                              <SelectContent>
                                                <SelectItem value="__NONE__">
                                                  + Add venue
                                                </SelectItem>
                                                {venues.map((v) => (
                                                  <SelectItem
                                                    key={v.id}
                                                    value={String(v.id)}
                                                  >
                                                    {v.name}
                                                  </SelectItem>
                                                ))}
                                              </SelectContent>
                                            </Select>
                                          )}

                                        {u.staffAssignments.length > 0 && (
                                          <div className="flex flex-wrap gap-1">
                                            {u.staffAssignments.map((a) => (
                                              <Badge
                                                key={a.assignmentId}
                                                variant="secondary"
                                                className="gap-1 pr-1"
                                              >
                                                <span>{a.venueName}</span>
                                                <button
                                                  type="button"
                                                  className="rounded-full p-0.5 hover:bg-muted-foreground/20"
                                                  aria-label={`Remove ${a.venueName}`}
                                                  onClick={() =>
                                                    void removeStaffAssignment(
                                                      a.assignmentId,
                                                    )
                                                  }
                                                >
                                                  <X className="size-3" />
                                                </button>
                                              </Badge>
                                            ))}
                                          </div>
                                        )}

                                        {u.role === "ADMIN" && (
                                          <span className="text-xs text-muted-foreground">
                                            All venues
                                          </span>
                                        )}
                                      </div>
                                    </TableCell>

                                    <TableCell>
                                      {isEditing ? (
                                        <div className="flex flex-wrap gap-1.5">
                                          <Button
                                            type="button"
                                            size="xs"
                                            disabled={busy}
                                            onClick={() =>
                                              void saveUserRole(u.userId)
                                            }
                                          >
                                            Save
                                          </Button>
                                          <Button
                                            type="button"
                                            size="xs"
                                            variant="outline"
                                            onClick={() =>
                                              setEditingUserId(null)
                                            }
                                          >
                                            Cancel
                                          </Button>
                                        </div>
                                      ) : resettingPasswordUserId ===
                                        u.userId ? (
                                        <div className="flex flex-wrap items-center gap-1.5">
                                          <Input
                                            type="password"
                                            minLength={8}
                                            maxLength={72}
                                            className="h-7 w-40 text-xs"
                                            placeholder="New password (8+ chars)"
                                            value={newUserPasswordInput}
                                            onChange={(e) =>
                                              setNewUserPasswordInput(
                                                e.target.value,
                                              )
                                            }
                                          />
                                          <Button
                                            type="button"
                                            size="xs"
                                            disabled={busy}
                                            onClick={() =>
                                              void saveUserPassword(u.userId)
                                            }
                                          >
                                            Save
                                          </Button>
                                          <Button
                                            type="button"
                                            size="xs"
                                            variant="outline"
                                            onClick={() => {
                                              setResettingPasswordUserId(null);
                                              setNewUserPasswordInput("");
                                            }}
                                          >
                                            Cancel
                                          </Button>
                                        </div>
                                      ) : (
                                        <div className="flex flex-wrap gap-1.5">
                                          <Button
                                            type="button"
                                            size="xs"
                                            variant="outline"
                                            onClick={() => startEditUser(u)}
                                          >
                                            Edit Role
                                          </Button>
                                          <Button
                                            type="button"
                                            size="xs"
                                            variant="secondary"
                                            onClick={() =>
                                              startResetUserPassword(u)
                                            }
                                          >
                                            Reset Password
                                          </Button>
                                        </div>
                                      )}
                                    </TableCell>
                                  </TableRow>
                                );
                              })}
                            </TableBody>
                          </Table>
                        </CardContent>
                      </Card>
                    </div>
                  </TabsContent>
                </>
              )}
            </div>
          </ScrollArea>
        </Tabs>
      </DialogContent>
    </Dialog>
  );
}
