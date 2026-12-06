import { useEffect, useState, type ChangeEvent, type FormEvent } from "react";

import {
  BarChart3,
  CalendarDays,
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

import { useAuth } from "../context/AuthContext";
import "./AdminDashboard.css";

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

async function readApiError(response: Response): Promise<string> {
  try {
    const body = await response.json();
    if (typeof body.detail === "string") {
      return body.detail;
    }
    if (typeof body.message === "string") {
      return body.message;
    }
  } catch {
    // Keep default HTTP message.
  }
  return `Request failed (HTTP ${response.status})`;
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

  if (!revRes.ok) throw new Error(await readApiError(revRes));
  if (!evRes.ok) throw new Error(await readApiError(evRes));
  if (!venRes.ok) throw new Error(await readApiError(venRes));
  if (!showRes.ok) throw new Error(await readApiError(showRes));
  if (!userRes.ok) throw new Error(await readApiError(userRes));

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
  if (eventId) params.set("eventId", eventId);
  if (query.trim()) params.set("q", query.trim());

  const qs = params.toString();
  const res = await fetch(`/api/admin/bookings${qs ? `?${qs}` : ""}`, {
    headers: { Authorization: `Bearer ${accessToken}` },
  });
  if (!res.ok) {
    throw new Error(await readApiError(res));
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
  const [newUserVenueId, setNewUserVenueId] = useState("");
  const [editingUserId, setEditingUserId] = useState<string | null>(null);
  const [editUserRole, setEditUserRole] = useState("USER");
  const [editUserEnabled, setEditUserEnabled] = useState(true);
  const [editUserVenueId, setEditUserVenueId] = useState("");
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
  const [bookingEventId, setBookingEventId] = useState("");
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
          fetchAdminBookings(accessToken!, "ALL", "", ""),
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
          setError(
            err instanceof Error
              ? err.message
              : "Failed to load admin dashboard.",
          );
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
      setError(
        err instanceof Error ? err.message : "Unable to refresh dashboard.",
      );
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
      setError(
        err instanceof Error ? err.message : "Booking search failed.",
      );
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
      setError("Poster image must be 300 KB or smaller.");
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

      if (!res.ok) throw new Error(await readApiError(res));

      setNotice(
        editingEventId
          ? "Event updated successfully."
          : "Event created successfully.",
      );
      resetEventForm();
      await reloadAll();
      onCatalogChanged?.();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not save event.");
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
      if (!res.ok) throw new Error(await readApiError(res));
      const outcome = (await res.json()) as {
        deleted: boolean;
        deactivated: boolean;
      };
      setNotice(
        outcome.deleted
          ? "Event deleted."
          : "Event has existing shows and was deactivated.",
      );
      await reloadAll();
      onCatalogChanged?.();
    } catch (err) {
      setError(
        err instanceof Error ? err.message : "Could not remove event.",
      );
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
      if (!res.ok) throw new Error(await readApiError(res));
      setVenName("");
      setVenCity("");
      setVenAddress("");
      setNotice("Venue created with seat inventory.");
      await reloadAll();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not create venue.");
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
      if (!res.ok) throw new Error(await readApiError(res));
      setShowStartTime("");
      setNotice("Showtime scheduled with seat inventory.");
      await reloadAll();
      onCatalogChanged?.();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not create show.");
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
      if (!res.ok) throw new Error(await readApiError(res));
      setEditingShowId(null);
      setNotice("Showtime updated (unsold seats repriced).");
      await reloadAll();
      onCatalogChanged?.();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not update show.");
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
            newUserRole === "STAFF" && newUserVenueId
              ? Number(newUserVenueId)
              : null,
          eventId: null,
        }),
      });
      if (!res.ok) throw new Error(await readApiError(res));
      setNewUserName("");
      setNewUserEmail("");
      setNewUserPassword("");
      setNewUserRole("USER");
      setNewUserVenueId("");
      setNotice("User account created.");
      await reloadAll();
    } catch (err) {
      setError(err instanceof Error ? err.message : "Could not create user.");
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
    setEditUserVenueId("");
  }

  function startResetUserPassword(target: AdminUserItem) {
    setEditingUserId(null);
    setResettingPasswordUserId(target.userId);
    setNewUserPasswordInput("");
  }

  async function saveUserPassword(targetUserId: string) {
    if (!accessToken) return;
    if (newUserPasswordInput.length < 8 || newUserPasswordInput.length > 72) {
      setError("New password must be between 8 and 72 characters.");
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
      if (!res.ok) throw new Error(await readApiError(res));
      setResettingPasswordUserId(null);
      setNewUserPasswordInput("");
      setNotice("User password updated.");
    } catch (err) {
      setError(
        err instanceof Error ? err.message : "Could not update user password.",
      );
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
            editUserRole === "STAFF" && editUserVenueId
              ? Number(editUserVenueId)
              : null,
          eventId: null,
        }),
      });
      if (!res.ok) throw new Error(await readApiError(res));
      setEditingUserId(null);
      setNotice("User role updated.");
      await reloadAll();
    } catch (err) {
      setError(
        err instanceof Error ? err.message : "Could not update user role.",
      );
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
      if (!res.ok) throw new Error(await readApiError(res));
      await reloadAll();
    } catch (err) {
      setError(
        err instanceof Error
          ? err.message
          : "Could not remove venue assignment.",
      );
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="admin-backdrop" onClick={onClose}>
      <section
        className="admin-modal"
        role="dialog"
        aria-modal="true"
        aria-labelledby="admin-dashboard-title"
        onClick={(e) => e.stopPropagation()}
      >
        <header className="admin-header">
          <div>
            <span className="admin-eyebrow">
              <ShieldCheck size={14} /> ADMIN OPERATIONS · {user?.email}
            </span>
            <h2 id="admin-dashboard-title">FlashTix Admin Dashboard</h2>
          </div>

          <div className="admin-header-actions">
            <button
              type="button"
              className="admin-refresh-btn"
              disabled={busy}
              onClick={() => void reloadAll()}
            >
              <RefreshCw size={15} /> Refresh
            </button>
            <button
              type="button"
              className="admin-close-btn"
              onClick={onClose}
              aria-label="Close admin dashboard"
            >
              <X size={20} />
            </button>
          </div>
        </header>

        <nav className="admin-tabs" aria-label="Admin sections">
          <button
            type="button"
            className={tab === "revenue" ? "active" : ""}
            onClick={() => setTab("revenue")}
          >
            <BarChart3 size={16} /> Revenue & Metrics
          </button>
          <button
            type="button"
            className={tab === "events" ? "active" : ""}
            onClick={() => setTab("events")}
          >
            <CalendarDays size={16} /> Events ({events.length})
          </button>
          <button
            type="button"
            className={tab === "shows" ? "active" : ""}
            onClick={() => setTab("shows")}
          >
            <Ticket size={16} /> Shows & Venues ({shows.length})
          </button>
          <button
            type="button"
            className={tab === "bookings" ? "active" : ""}
            onClick={() => setTab("bookings")}
          >
            <Search size={16} /> Bookings ({bookings.length})
          </button>
          <button
            type="button"
            className={tab === "users" ? "active" : ""}
            onClick={() => setTab("users")}
          >
            <Users size={16} /> Users & Roles ({adminUsers.length})
          </button>
        </nav>

        {error && (
          <div className="admin-alert error" role="alert">
            {error}
          </div>
        )}
        {notice && (
          <div className="admin-alert notice" role="status">
            {notice}
          </div>
        )}

        {loading ? (
          <p className="admin-loading">Loading admin analytics and catalog...</p>
        ) : (
          <div className="admin-body">
            {tab === "revenue" && report && (
              <>
                <div className="admin-kpi-grid">
                  <div className="admin-kpi-card">
                    <span>Revenue Collected</span>
                    <strong>{formatInr(Number(report.revenueCollectedInr))}</strong>
                    <small>{report.confirmedBookings} confirmed bookings</small>
                  </div>
                  <div className="admin-kpi-card">
                    <span>Confirmed Tickets</span>
                    <strong>{report.totalConfirmedTickets}</strong>
                    <small>{report.checkedInTickets} checked in at gate</small>
                  </div>
                  <div className="admin-kpi-card">
                    <span>Pending Payments</span>
                    <strong>{report.pendingPaymentsCount}</strong>
                    <small>{formatInr(Number(report.pendingPaymentsAmountInr))}</small>
                  </div>
                  <div className="admin-kpi-card">
                    <span>Failed / Compensation</span>
                    <strong>
                      {report.failedPaymentsCount} /{" "}
                      {report.openCompensationCasesCount} open
                    </strong>
                    <small>
                      {report.totalCompensationCasesCount} total compensation cases
                    </small>
                  </div>
                </div>

                <div className="admin-status-strip">
                  <span>Total: {report.totalBookings}</span>
                  <span>Held: {report.heldBookings}</span>
                  <span>Confirmed: {report.confirmedBookings}</span>
                  <span>Cancelled: {report.cancelledBookings}</span>
                  <span>Expired: {report.expiredBookings}</span>
                </div>

                <h3 className="admin-section-title">Event-wise Performance</h3>
                <div className="admin-table-wrap">
                  <table className="admin-table">
                    <thead>
                      <tr>
                        <th>Event</th>
                        <th>Category</th>
                        <th>State</th>
                        <th>Shows</th>
                        <th>Confirmed</th>
                        <th>Tickets</th>
                        <th>Revenue</th>
                        <th>Pending</th>
                      </tr>
                    </thead>
                    <tbody>
                      {report.eventPerformance.map((row) => (
                        <tr key={row.eventId}>
                          <td>{row.eventTitle}</td>
                          <td>{row.category}</td>
                          <td>{row.active ? "Active" : "Inactive"}</td>
                          <td>{row.showCount}</td>
                          <td>{row.confirmedBookings}</td>
                          <td>{row.confirmedTickets}</td>
                          <td>{formatInr(Number(row.revenueCollectedInr))}</td>
                          <td>{row.pendingPaymentsCount}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </>
            )}

            {tab === "events" && (
              <div className="admin-split">
                <form className="admin-form" onSubmit={submitEventForm}>
                  <h3>
                    {editingEventId
                      ? `Edit Event #${editingEventId}`
                      : "Create New Event"}
                  </h3>
                  <label>
                    <span>Title</span>
                    <input
                      required
                      value={evTitle}
                      onChange={(e) => setEvTitle(e.target.value)}
                      placeholder="Neon Echoes Live"
                    />
                  </label>
                  <div className="admin-form-row">
                    <label>
                      <span>Category</span>
                      <select
                        value={evCategory}
                        onChange={(e) => setEvCategory(e.target.value)}
                      >
                        {CATEGORIES.map((c) => (
                          <option key={c} value={c}>
                            {c}
                          </option>
                        ))}
                      </select>
                    </label>
                    <label>
                      <span>Start Time</span>
                      <input
                        type="datetime-local"
                        required
                        value={evStartTime}
                        onChange={(e) => setEvStartTime(e.target.value)}
                      />
                    </label>
                  </div>
                  <div className="admin-form-row">
                    <label>
                      <span>Venue Name</span>
                      <input
                        required
                        value={evVenueName}
                        onChange={(e) => setEvVenueName(e.target.value)}
                        placeholder="Phoenix Arena"
                      />
                    </label>
                    <label>
                      <span>City</span>
                      <input
                        required
                        value={evCity}
                        onChange={(e) => setEvCity(e.target.value)}
                        placeholder="Bengaluru"
                      />
                    </label>
                  </div>
                  <label>
                    <span>Description</span>
                    <textarea
                      rows={2}
                      value={evDescription}
                      onChange={(e) => setEvDescription(e.target.value)}
                      placeholder="Describe the event..."
                    />
                  </label>
                  <label>
                    <span>Poster URL (or upload image ≤ 300 KB)</span>
                    <input
                      value={evPosterUrl}
                      onChange={(e) => setEvPosterUrl(e.target.value)}
                      placeholder="https://... or upload below"
                    />
                    <input
                      type="file"
                      accept="image/png,image/jpeg,image/webp"
                      onChange={handlePosterFile}
                    />
                  </label>
                  <label className="admin-checkbox">
                    <input
                      type="checkbox"
                      checked={evActive}
                      onChange={(e) => setEvActive(e.target.checked)}
                    />
                    <span>Active in public catalog</span>
                  </label>
                  <div className="admin-form-actions">
                    <button type="submit" disabled={busy}>
                      <Plus size={16} />
                      {editingEventId ? "Save Changes" : "Create Event"}
                    </button>
                    {editingEventId && (
                      <button
                        type="button"
                        className="secondary"
                        onClick={resetEventForm}
                      >
                        Cancel Edit
                      </button>
                    )}
                  </div>
                </form>

                <div className="admin-list-panel">
                  <h3>All Events</h3>
                  <div className="admin-card-list">
                    {events.map((ev) => (
                      <article className="admin-item-card" key={ev.id}>
                        <div>
                          <div className="admin-item-badges">
                            <span>{ev.category}</span>
                            <span className={ev.active ? "ok" : "muted"}>
                              {ev.active ? "ACTIVE" : "INACTIVE"}
                            </span>
                          </div>
                          <h4>{ev.title}</h4>
                          <p>
                            {ev.venueName}, {ev.city} ·{" "}
                            {formatDate(ev.startTime)}
                          </p>
                        </div>
                        <div className="admin-item-actions">
                          <button
                            type="button"
                            onClick={() => startEditEvent(ev)}
                          >
                            <Edit3 size={15} /> Edit
                          </button>
                          <button
                            type="button"
                            className="danger"
                            disabled={busy}
                            onClick={() =>
                              void deleteOrDeactivateEvent(ev.id)
                            }
                          >
                            <Trash2 size={15} /> Remove
                          </button>
                        </div>
                      </article>
                    ))}
                  </div>
                </div>
              </div>
            )}

            {tab === "shows" && (
              <div className="admin-shows-layout">
                <div className="admin-forms-row">
                  <form className="admin-form" onSubmit={submitShowForm}>
                    <h3>Schedule Showtime</h3>
                    <label>
                      <span>Event</span>
                      <select
                        required
                        value={showEventId}
                        onChange={(e) => setShowEventId(e.target.value)}
                      >
                        {events.map((ev) => (
                          <option key={ev.id} value={ev.id}>
                            {ev.title}
                          </option>
                        ))}
                      </select>
                    </label>
                    <label>
                      <span>Venue</span>
                      <select
                        required
                        value={showVenueId}
                        onChange={(e) => setShowVenueId(e.target.value)}
                      >
                        {venues.map((v) => (
                          <option key={v.id} value={v.id}>
                            {v.name} ({v.city} · {v.totalSeats} seats)
                          </option>
                        ))}
                      </select>
                    </label>
                    <div className="admin-form-row">
                      <label>
                        <span>Start Time</span>
                        <input
                          type="datetime-local"
                          required
                          value={showStartTime}
                          onChange={(e) => setShowStartTime(e.target.value)}
                        />
                      </label>
                      <label>
                        <span>Ticket Price (INR)</span>
                        <input
                          type="number"
                          step="0.01"
                          min="0"
                          required
                          value={showPrice}
                          onChange={(e) => setShowPrice(e.target.value)}
                        />
                      </label>
                    </div>
                    <button type="submit" disabled={busy}>
                      <Plus size={16} /> Create Show
                    </button>
                  </form>

                  <form className="admin-form" onSubmit={submitVenueForm}>
                    <h3>Create Venue & Seats</h3>
                    <div className="admin-form-row">
                      <label>
                        <span>Venue Name</span>
                        <input
                          required
                          value={venName}
                          onChange={(e) => setVenName(e.target.value)}
                          placeholder="IMAX Screen 1"
                        />
                      </label>
                      <label>
                        <span>City</span>
                        <input
                          required
                          value={venCity}
                          onChange={(e) => setVenCity(e.target.value)}
                          placeholder="Mumbai"
                        />
                      </label>
                    </div>
                    <label>
                      <span>Address</span>
                      <input
                        value={venAddress}
                        onChange={(e) => setVenAddress(e.target.value)}
                        placeholder="Optional street address"
                      />
                    </label>
                    <div className="admin-form-row">
                      <label>
                        <span>Rows</span>
                        <input
                          type="number"
                          min="1"
                          max="26"
                          required
                          value={venRows}
                          onChange={(e) => setVenRows(e.target.value)}
                        />
                      </label>
                      <label>
                        <span>Seats / Row</span>
                        <input
                          type="number"
                          min="1"
                          max="50"
                          required
                          value={venSeatsPerRow}
                          onChange={(e) => setVenSeatsPerRow(e.target.value)}
                        />
                      </label>
                    </div>
                    <button type="submit" disabled={busy}>
                      <Plus size={16} /> Create Venue
                    </button>
                  </form>
                </div>

                <h3 className="admin-section-title">Scheduled Shows</h3>
                <div className="admin-table-wrap">
                  <table className="admin-table">
                    <thead>
                      <tr>
                        <th>ID</th>
                        <th>Event</th>
                        <th>Venue</th>
                        <th>Start Time</th>
                        <th>Status</th>
                        <th>Inventory</th>
                        <th>Price</th>
                        <th>Actions</th>
                      </tr>
                    </thead>
                    <tbody>
                      {shows.map((s) => (
                        <tr key={s.showId}>
                          <td>#{s.showId}</td>
                          <td>{s.eventTitle}</td>
                          <td>
                            {s.venueName}, {s.city}
                          </td>
                          <td>
                            {editingShowId === s.showId ? (
                              <input
                                type="datetime-local"
                                value={editShowTime}
                                onChange={(e) =>
                                  setEditShowTime(e.target.value)
                                }
                              />
                            ) : (
                              formatDate(s.startTime)
                            )}
                          </td>
                          <td>
                            {editingShowId === s.showId ? (
                              <select
                                value={editShowStatus}
                                onChange={(e) =>
                                  setEditShowStatus(e.target.value)
                                }
                              >
                                <option value="SCHEDULED">SCHEDULED</option>
                                <option value="CANCELLED">CANCELLED</option>
                                <option value="COMPLETED">COMPLETED</option>
                              </select>
                            ) : (
                              s.status
                            )}
                          </td>
                          <td>
                            {s.bookedSeats} booked / {s.heldSeats} held /{" "}
                            {s.totalSeats} total
                          </td>
                          <td>
                            {editingShowId === s.showId ? (
                              <input
                                type="number"
                                step="0.01"
                                min="0"
                                value={editShowPrice}
                                onChange={(e) =>
                                  setEditShowPrice(e.target.value)
                                }
                              />
                            ) : (
                              formatInr(Number(s.ticketPrice))
                            )}
                          </td>
                          <td>
                            {editingShowId === s.showId ? (
                              <div className="admin-inline-btns">
                                <button
                                  type="button"
                                  disabled={busy}
                                  onClick={() => void saveShowUpdate(s.showId)}
                                >
                                  Save
                                </button>
                                <button
                                  type="button"
                                  className="secondary"
                                  onClick={() => setEditingShowId(null)}
                                >
                                  Cancel
                                </button>
                              </div>
                            ) : (
                              <button
                                type="button"
                                onClick={() => startEditShow(s)}
                              >
                                Edit
                              </button>
                            )}
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </div>
            )}

            {tab === "bookings" && (
              <div>
                <form className="admin-search-bar" onSubmit={searchBookings}>
                  <input
                    value={bookingQuery}
                    onChange={(e) => setBookingQuery(e.target.value)}
                    placeholder="Search by booking ID, user email/name, or event..."
                  />
                  <select
                    value={bookingStatus}
                    onChange={(e) => setBookingStatus(e.target.value)}
                  >
                    <option value="ALL">All Statuses</option>
                    <option value="CONFIRMED">Confirmed</option>
                    <option value="HELD">Held</option>
                    <option value="CANCELLED">Cancelled</option>
                    <option value="EXPIRED">Expired</option>
                  </select>
                  <select
                    value={bookingEventId}
                    onChange={(e) => setBookingEventId(e.target.value)}
                  >
                    <option value="">All Events</option>
                    {events.map((ev) => (
                      <option key={ev.id} value={ev.id}>
                        {ev.title}
                      </option>
                    ))}
                  </select>
                  <button type="submit" disabled={busy}>
                    <Search size={15} /> Search
                  </button>
                </form>

                <div className="admin-table-wrap">
                  <table className="admin-table">
                    <thead>
                      <tr>
                        <th>Reservation ID</th>
                        <th>Customer</th>
                        <th>Event / Show</th>
                        <th>Status</th>
                        <th>Seats</th>
                        <th>Total</th>
                        <th>Payment</th>
                        <th>Tickets</th>
                      </tr>
                    </thead>
                    <tbody>
                      {bookings.map((b) => (
                        <tr key={b.reservationId}>
                          <td>
                            <code>{b.reservationId.slice(0, 8)}...</code>
                          </td>
                          <td>
                            <div>{b.userFullName ?? "Guest"}</div>
                            <small>{b.userEmail ?? "-"}</small>
                          </td>
                          <td>
                            <div>{b.eventTitle}</div>
                            <small>{formatDate(b.showStartTime)}</small>
                          </td>
                          <td>{b.status}</td>
                          <td>{b.seatCount}</td>
                          <td>{formatInr(Number(b.totalPrice))}</td>
                          <td>{b.paymentStatus ?? "-"}</td>
                          <td>{b.ticketCount}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </div>
            )}

            {tab === "users" && (
              <div className="admin-split">
                <form className="admin-form" onSubmit={submitCreateUser}>
                  <h3>Create User & Assign Role</h3>
                  <label>
                    <span>Full Name</span>
                    <input
                      required
                      value={newUserName}
                      onChange={(e) => setNewUserName(e.target.value)}
                      placeholder="Gate Staff / Co-Admin"
                    />
                  </label>
                  <label>
                    <span>Email</span>
                    <input
                      type="email"
                      required
                      value={newUserEmail}
                      onChange={(e) => setNewUserEmail(e.target.value)}
                      placeholder="staff@flashtix.local"
                    />
                  </label>
                  <label>
                    <span>Password (min 8 characters)</span>
                    <input
                      type="password"
                      minLength={8}
                      required
                      value={newUserPassword}
                      onChange={(e) => setNewUserPassword(e.target.value)}
                      placeholder="Strong password"
                    />
                  </label>
                  <label>
                    <span>Role</span>
                    <select
                      value={newUserRole}
                      onChange={(e) => setNewUserRole(e.target.value)}
                    >
                      <option value="USER">USER</option>
                      <option value="STAFF">STAFF</option>
                      <option value="ADMIN">ADMIN</option>
                    </select>
                  </label>
                  {newUserRole === "STAFF" && (
                    <label>
                      <span>Assign Venue (for Gate Scanner)</span>
                      <select
                        value={newUserVenueId}
                        onChange={(e) => setNewUserVenueId(e.target.value)}
                      >
                        <option value="">Select venue (optional)</option>
                        {venues.map((v) => (
                          <option key={v.id} value={v.id}>
                            {v.name} ({v.city})
                          </option>
                        ))}
                      </select>
                    </label>
                  )}
                  <button type="submit" disabled={busy}>
                    <UserPlus size={16} /> Create User
                  </button>
                </form>

                <div className="admin-list-panel">
                  <h3>All Accounts ({adminUsers.length})</h3>
                  <div className="admin-table-wrap">
                    <table className="admin-table">
                      <thead>
                        <tr>
                          <th>User</th>
                          <th>Role</th>
                          <th>Status</th>
                          <th>Venue Access</th>
                          <th>Actions</th>
                        </tr>
                      </thead>
                      <tbody>
                        {adminUsers.map((u) => {
                          const isEditing = editingUserId === u.userId;
                          const isSelf = user?.userId === u.userId;
                          return (
                            <tr key={u.userId}>
                              <td>
                                <div>
                                  {u.fullName}
                                  {isSelf ? " (You)" : ""}
                                </div>
                                <small>{u.email}</small>
                              </td>
                              <td>
                                {isEditing ? (
                                  <select
                                    value={editUserRole}
                                    disabled={isSelf}
                                    onChange={(e) =>
                                      setEditUserRole(e.target.value)
                                    }
                                  >
                                    <option value="USER">USER</option>
                                    <option value="STAFF">STAFF</option>
                                    <option value="ADMIN">ADMIN</option>
                                  </select>
                                ) : (
                                  <span
                                    className={`role-pill ${u.role.toLowerCase()}`}
                                  >
                                    {u.role}
                                  </span>
                                )}
                              </td>
                              <td>
                                {isEditing ? (
                                  <label className="admin-checkbox">
                                    <input
                                      type="checkbox"
                                      disabled={isSelf}
                                      checked={editUserEnabled}
                                      onChange={(e) =>
                                        setEditUserEnabled(e.target.checked)
                                      }
                                    />
                                    <span>Enabled</span>
                                  </label>
                                ) : u.enabled ? (
                                  "Active"
                                ) : (
                                  "Disabled"
                                )}
                              </td>
                              <td>
                                {isEditing && editUserRole === "STAFF" && (
                                  <select
                                    value={editUserVenueId}
                                    onChange={(e) =>
                                      setEditUserVenueId(e.target.value)
                                    }
                                  >
                                    <option value="">+ Add venue</option>
                                    {venues.map((v) => (
                                      <option key={v.id} value={v.id}>
                                        {v.name}
                                      </option>
                                    ))}
                                  </select>
                                )}
                                {u.staffAssignments.length > 0 && (
                                  <div className="admin-assignment-chips">
                                    {u.staffAssignments.map((a) => (
                                      <span
                                        className="assignment-chip"
                                        key={a.assignmentId}
                                      >
                                        {a.venueName}
                                        <button
                                          type="button"
                                          aria-label={`Remove ${a.venueName}`}
                                          onClick={() =>
                                            void removeStaffAssignment(
                                              a.assignmentId,
                                            )
                                          }
                                        >
                                          ×
                                        </button>
                                      </span>
                                    ))}
                                  </div>
                                )}
                                {u.role === "ADMIN" && (
                                  <small>All venues</small>
                                )}
                              </td>
                              <td>
                                {isEditing ? (
                                  <div className="admin-inline-btns">
                                    <button
                                      type="button"
                                      disabled={busy}
                                      onClick={() =>
                                        void saveUserRole(u.userId)
                                      }
                                    >
                                      Save
                                    </button>
                                    <button
                                      type="button"
                                      className="secondary"
                                      onClick={() => setEditingUserId(null)}
                                    >
                                      Cancel
                                    </button>
                                  </div>
                                ) : resettingPasswordUserId === u.userId ? (
                                  <div className="admin-inline-btns">
                                    <input
                                      type="password"
                                      minLength={8}
                                      maxLength={72}
                                      placeholder="New password (8+ chars)"
                                      value={newUserPasswordInput}
                                      onChange={(e) =>
                                        setNewUserPasswordInput(e.target.value)
                                      }
                                    />
                                    <button
                                      type="button"
                                      disabled={busy}
                                      onClick={() =>
                                        void saveUserPassword(u.userId)
                                      }
                                    >
                                      Save
                                    </button>
                                    <button
                                      type="button"
                                      className="secondary"
                                      onClick={() => {
                                        setResettingPasswordUserId(null);
                                        setNewUserPasswordInput("");
                                      }}
                                    >
                                      Cancel
                                    </button>
                                  </div>
                                ) : (
                                  <div className="admin-inline-btns">
                                    <button
                                      type="button"
                                      onClick={() => startEditUser(u)}
                                    >
                                      Edit Role
                                    </button>
                                    <button
                                      type="button"
                                      className="secondary"
                                      onClick={() => startResetUserPassword(u)}
                                    >
                                      Reset Password
                                    </button>
                                  </div>
                                )}
                              </td>
                            </tr>
                          );
                        })}
                      </tbody>
                    </table>
                  </div>
                </div>
              </div>
            )}
          </div>
        )}
      </section>
    </div>
  );
}
