import type { Metadata } from "next";
import { Suspense } from "react";
import { Header, Footer } from "@/components/shell";
import { PreviewProvider } from "@/components/preview-state";
import "./globals.css";

export const metadata: Metadata = {
  title: {
    default: "JustServe — Find your next good thing",
    template: "%s | JustServe Preview",
  },
  description:
    "A desktop and mobile preview of a more connected JustServe. Explore sample volunteer opportunities near you.",
  robots: { index: false, follow: false },
  icons: { icon: "/favicon.ico" },
};
export default function RootLayout({
  children,
}: {
  children: React.ReactNode;
}) {
  return (
    <html lang="en">
      <body>
        <a className="skip-link" href="#main-content">
          Skip to main content
        </a>
        <PreviewProvider>
          <Header />
          <Suspense
            fallback={
              <main id="main-content" className="content-width empty-state">
                <p role="status">Finding your next good thing…</p>
              </main>
            }
          >
            {children}
          </Suspense>
          <Footer />
        </PreviewProvider>
      </body>
    </html>
  );
}
