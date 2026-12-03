"use client";

import Link from "next/link";
import { usePathname } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import { Menu, UserRound, X } from "lucide-react";

const links = [
  { href: "/", label: "Home" },
  { href: "/projects", label: "Discover" },
  { href: "/saved", label: "Saved" },
  { href: "/dashboard", label: "My plans" },
];
export function Header() {
  const pathname = usePathname();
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
    const desktop = window.matchMedia("(min-width: 761px)");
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
            {links.map(({ href, label }) => (
              <Link
                key={href}
                href={href}
                onClick={() => setMenuOpen(false)}
                aria-current={
                  (href === "/" ? pathname === "/" : pathname.startsWith(href))
                    ? "page"
                    : undefined
                }
              >
                {label}
              </Link>
            ))}
          </nav>
          <Link
            className="header-account"
            href="/sign-in"
            onClick={() => setMenuOpen(false)}
          >
            <span className="header-account-label">Sign in/Sign up</span>
            <span className="header-account-mobile-label">Sign In</span>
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
      <p>
        Preview only. Organizations, opportunities, and availability are sample
        data.
        <br />
        No real reservations or emails are created.
      </p>
      <Link href="/projects">Find an opportunity</Link>
    </footer>
  );
}
