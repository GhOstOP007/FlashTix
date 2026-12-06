import { useState, type FormEvent } from "react";
import {
  Eye,
  EyeOff,
  KeyRound,
  LockKeyhole,
  Mail,
  UserRound,
  X,
} from "lucide-react";

import { useAuth } from "../context/AuthContext";
import "./AuthModal.css";

interface AuthModalProps {
  initialResetToken?: string | null;
  onClose: () => void;
}

type AuthMode = "login" | "register" | "forgot" | "reset";

async function readAuthError(response: Response): Promise<string> {
  try {
    const body = await response.json();
    if (typeof body.detail === "string") {
      return body.detail;
    }
    if (typeof body.message === "string") {
      return body.message;
    }
  } catch {
    // Keep fallback status text.
  }
  return `Request failed (HTTP ${response.status})`;
}

export default function AuthModal({
  initialResetToken = null,
  onClose,
}: AuthModalProps) {
  const { login, register } = useAuth();

  const [mode, setMode] = useState<AuthMode>(
    initialResetToken ? "reset" : "login",
  );
  const [fullName, setFullName] = useState("");
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [resetToken, setResetToken] = useState(initialResetToken ?? "");

  const [showPassword, setShowPassword] = useState(false);

  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  function switchMode(nextMode: AuthMode, keepNotice = false) {
    setMode(nextMode);
    setError(null);
    if (!keepNotice) {
      setNotice(null);
    }
    setPassword("");
    setShowPassword(false);
  }

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();

    if (loading) return;

    setError(null);
    setNotice(null);

    if (mode === "register") {
      if (fullName.trim().length === 0) {
        setError("Please enter your full name.");
        return;
      }

      if (password.length < 8 || password.length > 72) {
        setError("Password must be between 8 and 72 characters.");
        return;
      }
    }

    if (mode === "reset") {
      if (!resetToken.trim()) {
        setError("Please enter your password reset token.");
        return;
      }
      if (password.length < 8 || password.length > 72) {
        setError("New password must be between 8 and 72 characters.");
        return;
      }
    }

    setLoading(true);

    try {
      if (mode === "login") {
        await login(email.trim(), password);
        onClose();
      } else if (mode === "register") {
        await register(fullName.trim(), email.trim(), password);
        onClose();
      } else if (mode === "forgot") {
        const res = await fetch("/api/auth/forgot-password", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ email: email.trim() }),
        });
        if (!res.ok) {
          throw new Error(await readAuthError(res));
        }
        const data = (await res.json()) as { message?: string };
        setNotice(
          data.message ??
            "If an account exists for that email, a password reset link has been sent.",
        );
      } else {
        const res = await fetch("/api/auth/reset-password", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({
            token: resetToken.trim(),
            newPassword: password,
          }),
        });
        if (!res.ok) {
          throw new Error(await readAuthError(res));
        }
        setResetToken("");
        setNotice("Password reset successfully. Sign in with your new password.");
        switchMode("login", true);
      }
    } catch (err) {
      setError(err instanceof Error ? err.message : "Authentication failed.");
    } finally {
      setLoading(false);
    }
  }

  const heading =
    mode === "login"
      ? "Welcome back"
      : mode === "register"
        ? "Create your account"
        : mode === "forgot"
          ? "Forgot password?"
          : "Set a new password";

  const subtitle =
    mode === "login"
      ? "Sign in to reserve your next experience."
      : mode === "register"
        ? "Join FlashTix and start discovering events."
        : mode === "forgot"
          ? "Enter your email to receive a password reset link."
          : "Paste your reset token and choose a new password.";

  return (
    <div
      className="auth-backdrop"
      onMouseDown={(event) => {
        if (event.target === event.currentTarget) {
          onClose();
        }
      }}
    >
      <section
        className="auth-modal"
        role="dialog"
        aria-modal="true"
        aria-labelledby="auth-modal-title"
      >
        <button
          className="auth-close"
          type="button"
          aria-label="Close authentication"
          onClick={onClose}
        >
          <X size={21} />
        </button>

        <div className="auth-symbol">
          <LockKeyhole size={25} />
        </div>

        <h2 id="auth-modal-title">{heading}</h2>

        <p className="auth-subtitle">{subtitle}</p>

        {(mode === "login" || mode === "register") && (
          <div className="auth-tabs">
            <button
              type="button"
              className={mode === "login" ? "active" : ""}
              onClick={() => switchMode("login")}
              disabled={loading}
            >
              Sign In
            </button>

            <button
              type="button"
              className={mode === "register" ? "active" : ""}
              onClick={() => switchMode("register")}
              disabled={loading}
            >
              Register
            </button>
          </div>
        )}

        {error && (
          <div className="auth-error" role="alert">
            {error}
          </div>
        )}

        {notice && (
          <div className="auth-notice" role="status">
            {notice}
          </div>
        )}

        <form className="auth-form" onSubmit={handleSubmit}>
          {mode === "register" && (
            <label className="auth-field">
              <span>Full Name</span>

              <div className="auth-input-wrap">
                <UserRound size={18} />

                <input
                  type="text"
                  autoComplete="name"
                  placeholder="Your full name"
                  value={fullName}
                  onChange={(event) => setFullName(event.target.value)}
                  required
                  maxLength={120}
                />
              </div>
            </label>
          )}

          {(mode === "login" || mode === "register" || mode === "forgot") && (
            <label className="auth-field">
              <span>Email Address</span>

              <div className="auth-input-wrap">
                <Mail size={18} />

                <input
                  type="email"
                  autoComplete="email"
                  placeholder="you@example.com"
                  value={email}
                  onChange={(event) => setEmail(event.target.value)}
                  required
                  maxLength={255}
                />
              </div>
            </label>
          )}

          {mode === "reset" && (
            <label className="auth-field">
              <span>Reset Token</span>

              <div className="auth-input-wrap">
                <KeyRound size={18} />

                <input
                  type="text"
                  placeholder="Paste reset token"
                  value={resetToken}
                  onChange={(event) => setResetToken(event.target.value)}
                  required
                  maxLength={200}
                />
              </div>
            </label>
          )}

          {(mode === "login" || mode === "register" || mode === "reset") && (
            <label className="auth-field">
              <span>{mode === "reset" ? "New Password" : "Password"}</span>

              <div className="auth-input-wrap">
                <LockKeyhole size={18} />

                <input
                  type={showPassword ? "text" : "password"}
                  autoComplete={
                    mode === "login" ? "current-password" : "new-password"
                  }
                  placeholder={
                    mode === "reset"
                      ? "Choose a new password (8+ chars)"
                      : "Enter your password"
                  }
                  value={password}
                  onChange={(event) => setPassword(event.target.value)}
                  minLength={
                    mode === "register" || mode === "reset" ? 8 : undefined
                  }
                  maxLength={
                    mode === "register" || mode === "reset" ? 72 : undefined
                  }
                  required
                />

                <button
                  type="button"
                  className="auth-show-password"
                  aria-label={showPassword ? "Hide password" : "Show password"}
                  onClick={() => setShowPassword((previous) => !previous)}
                >
                  {showPassword ? <EyeOff size={17} /> : <Eye size={17} />}
                </button>
              </div>
            </label>
          )}

          {mode === "login" && (
            <div className="auth-forgot-row">
              <button
                type="button"
                className="auth-link-button"
                disabled={loading}
                onClick={() => switchMode("forgot")}
              >
                Forgot password?
              </button>
            </div>
          )}

          <button type="submit" className="auth-submit" disabled={loading}>
            {loading
              ? "Please wait..."
              : mode === "login"
                ? "Sign In"
                : mode === "register"
                  ? "Create Account"
                  : mode === "forgot"
                    ? "Send Reset Link"
                    : "Reset Password"}
          </button>
        </form>

        {(mode === "forgot" || mode === "reset") && (
          <div className="auth-footer-text">
            {mode === "forgot" ? (
              <button
                type="button"
                disabled={loading}
                onClick={() => switchMode("reset")}
              >
                Already have a reset token?
              </button>
            ) : (
              <button
                type="button"
                disabled={loading}
                onClick={() => switchMode("forgot")}
              >
                Request another link
              </button>
            )}
            <span>·</span>
            <button
              type="button"
              disabled={loading}
              onClick={() => switchMode("login")}
            >
              Back to Sign In
            </button>
          </div>
        )}

        {(mode === "login" || mode === "register") && (
          <p className="auth-footer-text">
            {mode === "login"
              ? "Don't have an account?"
              : "Already have an account?"}

            <button
              type="button"
              disabled={loading}
              onClick={() =>
                switchMode(mode === "login" ? "register" : "login")
              }
            >
              {mode === "login" ? "Register" : "Sign In"}
            </button>
          </p>
        )}
      </section>
    </div>
  );
}
