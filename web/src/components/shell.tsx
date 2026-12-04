"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import { Menu, UserRound, X } from "lucide-react";

const links = [
  { href: "/", label: "Home" },
  { href: "/projects", label: "Discover" },
  { href: "/find-volunteers", label: "Find Volunteers" },
  { href: "/get-inspired", label: "Get Inspired" },
  { href: "/saved", label: "Saved", requiresAuthentication: true },
  { href: "/dashboard", label: "My Plans", requiresAuthentication: true },
];
export type HeaderUser = { id: string; displayName: string };

// Supply a server-verified user when Kaiju/OIDC is connected. Saved items and
// guest signups in browser storage never establish an authenticated identity.
export function Header({ user = null }: { user?: HeaderUser | null }) {
  const pathname = usePathname() || "/";
  const isHome = pathname === "/";
  const [menuOpen, setMenuOpen] = useState(false);
  const headerRef = useRef<HTMLElement>(null);
  const menuButtonRef = useRef<HTMLButtonElement>(null);

  useEffect(() => {
    if (!menuOpen) return;

    function handleKeyDown(event: KeyboardEvent) {
      if (event.key === "Escape") {
        setMenuOpen(false);
        menuButtonRef.current?.focus();
      }
    }
    function handlePointerDown(event: PointerEvent) {
      if (!headerRef.current?.contains(event.target as Node)) {
        setMenuOpen(false);
      }
    }
    function handleFocusIn(event: FocusEvent) {
      if (!headerRef.current?.contains(event.target as Node)) {
        setMenuOpen(false);
      }
    }
    const desktop = window.matchMedia("(min-width: 1101px)");
    function handleViewportChange() {
      if (desktop.matches) setMenuOpen(false);
    }

    document.addEventListener("keydown", handleKeyDown);
    document.addEventListener("pointerdown", handlePointerDown);
    document.addEventListener("focusin", handleFocusIn);
    desktop.addEventListener("change", handleViewportChange);
    return () => {
      document.removeEventListener("keydown", handleKeyDown);
      document.removeEventListener("pointerdown", handlePointerDown);
      document.removeEventListener("focusin", handleFocusIn);
      desktop.removeEventListener("change", handleViewportChange);
    };
  }, [menuOpen]);

  return (
    <div className={`site-masthead${isHome ? " site-masthead--overlay" : ""}`}>
      <header className="site-header" ref={headerRef}>
        <div className="header-inner">
          <button
            ref={menuButtonRef}
            className="header-menu-toggle"
            type="button"
            aria-label={menuOpen ? "Close navigation" : "Open navigation"}
            aria-expanded={menuOpen}
            aria-controls="main-navigation"
            onClick={() => setMenuOpen(!menuOpen)}
          >
            {menuOpen ? (
              <X size={25} aria-hidden="true" />
            ) : (
              <Menu size={25} aria-hidden="true" />
            )}
          </button>
          <Link
            href="/"
            className="wordmark"
            aria-label="JustServe home"
            onClick={() => setMenuOpen(false)}
          >
            <img
              src="/images/justserve-logo.svg"
              alt="JustServe"
              width={180}
              height={39}
            />
          </Link>
          <nav
            id="main-navigation"
            className="main-nav"
            aria-label="Main navigation"
            data-open={menuOpen}
          >
            {links
              .filter((link) => !link.requiresAuthentication || user)
              .map(({ href, label }) => (
                <Link
                  key={href}
                  href={href}
                  onClick={() => setMenuOpen(false)}
                  aria-current={
                    (
                      href === "/"
                        ? pathname === "/"
                        : pathname.startsWith(href)
                    )
                      ? "page"
                      : undefined
                  }
                >
                  {label}
                </Link>
              ))}
          </nav>
          <Link
            className={`header-account${user ? " header-account--authenticated" : ""}`}
            href={user ? "/dashboard" : "/sign-in"}
            aria-label={user ? `Account for ${user.displayName}` : undefined}
            onClick={() => setMenuOpen(false)}
          >
            <span className="header-account-label">
              {user ? "My account" : "Sign in/Sign up"}
            </span>
            <span className="header-account-mobile-label">
              {user ? "Account" : "Sign In"}
            </span>
            <span className="header-avatar" aria-hidden="true">
              <UserRound size={23} strokeWidth={1.7} />
            </span>
          </Link>
        </div>
      </header>
    </div>
  );
}
export function Footer() {
  return (
    <footer className="site-footer">
      <div>
        <Link className="footer-brand" href="/" aria-label="JustServe home">
          <img
            src="/images/justserve-logo.svg"
            alt="JustServe"
            width={180}
            height={39}
          />
        </Link>
        <p>A little of your time. A lot of good.</p>
      </div>
      <Link href="/projects">Find an opportunity</Link>
    </footer>
  );
}
