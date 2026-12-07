import { useRef, useState, type FormEvent } from "react";
import {
  AlertCircle,
  CheckCircle2,
  Eye,
  EyeOff,
  KeyRound,
  LockKeyhole,
  Mail,
  UserRound,
} from "lucide-react";

import { toast } from "sonner";

import {
  DoodleEyes,
  type DoodleEyeState,
} from "@/components/DoodleEyes";
import { Alert, AlertDescription } from "@/components/ui/alert";
import { Button } from "@/components/ui/button";
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { Separator } from "@/components/ui/separator";
import { Tabs, TabsList, TabsTrigger } from "@/components/ui/tabs";
import { extractApiError, toFriendlyError } from "@/lib/apiError";
import { gsap, prefersReducedMotion, useGSAP } from "@/lib/gsap";
import { useAuth } from "../context/AuthContext";

interface AuthModalProps {
  initialResetToken?: string | null;
  onClose: () => void;
}

type AuthMode = "login" | "register" | "forgot" | "reset";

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
  const [passwordFocused, setPasswordFocused] = useState(false);
  const [gaze, setGaze] = useState<{ x: number; y: number }>({ x: 0, y: 0 });
  const formRef = useRef<HTMLFormElement | null>(null);
  const dialogRef = useRef<HTMLDivElement | null>(null);

  const eyeState: DoodleEyeState = passwordFocused
    ? showPassword
      ? "hiding"
      : "peeking"
    : "tracking";

  function updateGazeFromInput(input: HTMLInputElement) {
    const caretPos = input.selectionStart ?? input.value.length;
    const progress = Math.min(1, caretPos / 26);
    setGaze({
      x: -0.85 + progress * 1.7,
      y: 0.72,
    });
  }

  function handleDialogMouseMove(event: React.MouseEvent<HTMLDivElement>) {
    if (!dialogRef.current) return;
    const rect = dialogRef.current.getBoundingClientRect();
    if (rect.width === 0 || rect.height === 0) return;

    // Eyes sit near top-center of the dialog (~64px down from top edge).
    const eyeCenterX = rect.left + rect.width / 2;
    const eyeCenterY = rect.top + 64;
    const normX = Math.max(-1, Math.min(1, (event.clientX - eyeCenterX) / 140));
    const normY = Math.max(-1, Math.min(1, (event.clientY - eyeCenterY) / 140));
    setGaze({ x: normX, y: normY });
  }

  useGSAP(
    () => {
      if (prefersReducedMotion()) return;
      gsap.from(".js-auth-field", {
        y: 8,
        opacity: 0,
        duration: 0.28,
        stagger: 0.05,
        ease: "power2.out",
        clearProps: "transform,opacity",
      });
    },
    { dependencies: [mode], scope: formRef },
  );

  function switchMode(nextMode: AuthMode, keepNotice = false) {
    setMode(nextMode);
    setError(null);
    if (!keepNotice) {
      setNotice(null);
    }
    setPassword("");
    setShowPassword(false);
    setPasswordFocused(false);
    setGaze({ x: 0, y: 0 });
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
        toast.success("Signed in! Welcome back to FlashTix.");
        onClose();
      } else if (mode === "register") {
        await register(fullName.trim(), email.trim(), password);
        toast.success("Account created! You're signed in.");
        onClose();
      } else if (mode === "forgot") {
        const res = await fetch("/api/auth/forgot-password", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ email: email.trim() }),
        });
        if (!res.ok) {
          throw new Error(await extractApiError(res, "forgot-password"));
        }
        const data = (await res.json()) as { message?: string };
        const infoMessage =
          data.message ??
          "If an account exists for that email, a password reset link has been sent.";
        setNotice(infoMessage);
        toast.success(infoMessage);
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
          throw new Error(await extractApiError(res, "reset-password"));
        }
        setResetToken("");
        const successMessage =
          "Password reset successfully. Sign in with your new password.";
        setNotice(successMessage);
        toast.success(successMessage);
        switchMode("login", true);
      }
    } catch (err) {
      const friendly = toFriendlyError(
        err,
        "Authentication could not be completed. Please try again.",
      );
      setError(friendly);
      toast.error(friendly);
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
    <Dialog
      open
      onOpenChange={(open) => {
        if (!open) onClose();
      }}
    >
      <DialogContent
        ref={dialogRef}
        onMouseMove={handleDialogMouseMove}
        onMouseLeave={() => {
          if (!passwordFocused) {
            setGaze({ x: 0, y: 0 });
          }
        }}
        className="sm:max-w-md p-6"
      >
        <DialogHeader className="items-center text-center sm:items-center sm:text-center">
          <DoodleEyes eyeState={eyeState} gazeX={gaze.x} gazeY={gaze.y} />
          <DialogTitle id="auth-modal-title" className="text-xl font-bold">
            {heading}
          </DialogTitle>
          <DialogDescription>{subtitle}</DialogDescription>
        </DialogHeader>

        {(mode === "login" || mode === "register") && (
          <Tabs
            value={mode}
            onValueChange={(value) => {
              if (!loading && (value === "login" || value === "register")) {
                switchMode(value);
              }
            }}
          >
            <TabsList className="grid w-full grid-cols-2">
              <TabsTrigger value="login" disabled={loading}>
                Sign In
              </TabsTrigger>
              <TabsTrigger value="register" disabled={loading}>
                Register
              </TabsTrigger>
            </TabsList>
          </Tabs>
        )}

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

        <form ref={formRef} className="space-y-4" onSubmit={handleSubmit}>
          {mode === "register" && (
            <div className="js-auth-field space-y-1.5">
              <Label htmlFor="auth-full-name">Full Name</Label>
              <div className="relative">
                <UserRound className="pointer-events-none absolute top-1/2 left-3 size-4 -translate-y-1/2 text-muted-foreground" />
                <Input
                  id="auth-full-name"
                  type="text"
                  autoComplete="name"
                  placeholder="Your full name"
                  className="h-10 pl-9"
                  value={fullName}
                  onFocus={(event) => updateGazeFromInput(event.currentTarget)}
                  onKeyUp={(event) => updateGazeFromInput(event.currentTarget)}
                  onClick={(event) => updateGazeFromInput(event.currentTarget)}
                  onChange={(event) => {
                    setFullName(event.target.value);
                    updateGazeFromInput(event.currentTarget);
                  }}
                  required
                  maxLength={120}
                />
              </div>
            </div>
          )}

          {(mode === "login" || mode === "register" || mode === "forgot") && (
            <div className="js-auth-field space-y-1.5">
              <Label htmlFor="auth-email">Email Address</Label>
              <div className="relative">
                <Mail className="pointer-events-none absolute top-1/2 left-3 size-4 -translate-y-1/2 text-muted-foreground" />
                <Input
                  id="auth-email"
                  type="email"
                  autoComplete="email"
                  placeholder="you@example.com"
                  className="h-10 pl-9"
                  value={email}
                  onFocus={(event) => updateGazeFromInput(event.currentTarget)}
                  onKeyUp={(event) => updateGazeFromInput(event.currentTarget)}
                  onClick={(event) => updateGazeFromInput(event.currentTarget)}
                  onChange={(event) => {
                    setEmail(event.target.value);
                    updateGazeFromInput(event.currentTarget);
                  }}
                  required
                  maxLength={255}
                />
              </div>
            </div>
          )}

          {mode === "reset" && (
            <div className="js-auth-field space-y-1.5">
              <Label htmlFor="auth-reset-token">Reset Token</Label>
              <div className="relative">
                <KeyRound className="pointer-events-none absolute top-1/2 left-3 size-4 -translate-y-1/2 text-muted-foreground" />
                <Input
                  id="auth-reset-token"
                  type="text"
                  placeholder="Paste reset token"
                  className="h-10 pl-9 font-mono text-xs"
                  value={resetToken}
                  onFocus={(event) => updateGazeFromInput(event.currentTarget)}
                  onKeyUp={(event) => updateGazeFromInput(event.currentTarget)}
                  onClick={(event) => updateGazeFromInput(event.currentTarget)}
                  onChange={(event) => {
                    setResetToken(event.target.value);
                    updateGazeFromInput(event.currentTarget);
                  }}
                  required
                  maxLength={200}
                />
              </div>
            </div>
          )}

          {(mode === "login" || mode === "register" || mode === "reset") && (
            <div className="js-auth-field space-y-1.5">
              <div className="flex items-center justify-between">
                <Label htmlFor="auth-password">
                  {mode === "reset" ? "New Password" : "Password"}
                </Label>
                {mode === "login" && (
                  <Button
                    type="button"
                    variant="link"
                    size="xs"
                    className="h-auto p-0 text-xs"
                    disabled={loading}
                    onClick={() => switchMode("forgot")}
                  >
                    Forgot password?
                  </Button>
                )}
              </div>
              <div
                className="relative"
                onFocusCapture={() => setPasswordFocused(true)}
                onBlurCapture={(event) => {
                  if (!event.currentTarget.contains(event.relatedTarget)) {
                    setPasswordFocused(false);
                  }
                }}
              >
                <LockKeyhole className="pointer-events-none absolute top-1/2 left-3 size-4 -translate-y-1/2 text-muted-foreground" />
                <Input
                  id="auth-password"
                  type={showPassword ? "text" : "password"}
                  autoComplete={
                    mode === "login" ? "current-password" : "new-password"
                  }
                  placeholder={
                    mode === "reset"
                      ? "Choose a new password (8+ chars)"
                      : "Enter your password"
                  }
                  className="h-10 pr-10 pl-9"
                  value={password}
                  onFocus={(event) => {
                    setPasswordFocused(true);
                    updateGazeFromInput(event.currentTarget);
                  }}
                  onKeyUp={(event) => updateGazeFromInput(event.currentTarget)}
                  onClick={(event) => updateGazeFromInput(event.currentTarget)}
                  onChange={(event) => {
                    setPassword(event.target.value);
                    updateGazeFromInput(event.currentTarget);
                  }}
                  minLength={
                    mode === "register" || mode === "reset" ? 8 : undefined
                  }
                  maxLength={
                    mode === "register" || mode === "reset" ? 72 : undefined
                  }
                  required
                />
                <Button
                  type="button"
                  variant="ghost"
                  size="icon-sm"
                  className="absolute top-1/2 right-1 -translate-y-1/2 text-muted-foreground"
                  aria-label={showPassword ? "Hide password" : "Show password"}
                  onMouseDown={(event) => event.preventDefault()}
                  onClick={() => setShowPassword((previous) => !previous)}
                >
                  {showPassword ? (
                    <EyeOff className="size-4" />
                  ) : (
                    <Eye className="size-4" />
                  )}
                </Button>
              </div>
            </div>
          )}

          <Button type="submit" size="lg" className="w-full" disabled={loading}>
            {loading
              ? "Please wait..."
              : mode === "login"
                ? "Sign In"
                : mode === "register"
                  ? "Create Account"
                  : mode === "forgot"
                    ? "Send Reset Link"
                    : "Reset Password"}
          </Button>
        </form>

        <Separator />

        {(mode === "forgot" || mode === "reset") && (
          <div className="flex flex-wrap items-center justify-center gap-2 text-xs text-muted-foreground">
            {mode === "forgot" ? (
              <Button
                type="button"
                variant="link"
                size="xs"
                className="h-auto p-0"
                disabled={loading}
                onClick={() => switchMode("reset")}
              >
                Already have a reset token?
              </Button>
            ) : (
              <Button
                type="button"
                variant="link"
                size="xs"
                className="h-auto p-0"
                disabled={loading}
                onClick={() => switchMode("forgot")}
              >
                Request another link
              </Button>
            )}
            <span>·</span>
            <Button
              type="button"
              variant="link"
              size="xs"
              className="h-auto p-0"
              disabled={loading}
              onClick={() => switchMode("login")}
            >
              Back to Sign In
            </Button>
          </div>
        )}

        {(mode === "login" || mode === "register") && (
          <p className="flex items-center justify-center gap-1.5 text-center text-xs text-muted-foreground">
            <span>
              {mode === "login"
                ? "Don't have an account?"
                : "Already have an account?"}
            </span>
            <Button
              type="button"
              variant="link"
              size="xs"
              className="h-auto p-0"
              disabled={loading}
              onClick={() =>
                switchMode(mode === "login" ? "register" : "login")
              }
            >
              {mode === "login" ? "Register" : "Sign In"}
            </Button>
          </p>
        )}
      </DialogContent>
    </Dialog>
  );
}
