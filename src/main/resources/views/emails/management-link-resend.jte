@import lol.pbu.kaiju.notification.ResendLinksEmailView.BookingLinkItem
@param lol.pbu.kaiju.notification.ResendLinksEmailView view
<!DOCTYPE html>
<html lang="en">
<head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <title>Manage Your Volunteer Signup</title>
</head>
<body style="margin:0;padding:0;background-color:#F6F3EE;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif;color:#231F20;">
    <table role="presentation" width="100%" cellspacing="0" cellpadding="0" style="background-color:#F6F3EE;padding:24px 12px;">
        <tr>
            <td align="center">
                <table role="presentation" width="100%" cellspacing="0" cellpadding="0" style="max-width:600px;background-color:#FFFFFF;border:1px solid #DBD3CA;border-radius:12px;overflow:hidden;">
                    <tr>
                        <td style="background-color:#4A2545;padding:20px 24px;color:#FFFFFF;">
                            <div style="font-size:13px;font-weight:600;letter-spacing:0.04em;text-transform:uppercase;opacity:0.9;">Volunteer Monster</div>
                            <h1 style="margin:6px 0 0 0;font-size:22px;line-height:1.3;font-weight:700;color:#FFFFFF;">Your signup management ${view.links().size() == 1 ? "link" : "links"}</h1>
                        </td>
                    </tr>
                    <tr>
                        <td style="padding:24px;">
                            <p style="margin:0 0 16px 0;font-size:16px;line-height:1.5;">${view.greeting()}</p>
                            <p style="margin:0 0 20px 0;font-size:15px;line-height:1.6;">
                                Here ${view.links().size() == 1 ? "is your requested link" : "are your requested links"} to view or cancel your volunteer ${view.links().size() == 1 ? "signup" : "signups"} for <strong>${view.projectTitle()}</strong> with
                                @if(view.organizationWebsiteUrl() != null)
                                    <a href="${view.organizationWebsiteUrl()}" style="color:#4A2545;text-decoration:underline;">${view.organizationName()}</a>.
                                @else
                                    <strong>${view.organizationName()}</strong>.
                                @endif
                            </p>

                            <table role="presentation" width="100%" cellspacing="0" cellpadding="0" style="background-color:#FAF8F5;border:1px solid #E8E1D8;border-radius:8px;margin-bottom:20px;">
                                <tr>
                                    <td style="padding:16px 18px;font-size:14px;line-height:1.6;">
                                        <div style="margin-bottom:8px;"><strong>Date:</strong> ${view.dateRangeLabel()}</div>
                                        <div style="margin-bottom:8px;"><strong>Time:</strong> ${view.timeRangeLabel()}</div>
                                        <div>
                                            <strong>Where:</strong>
                                            @if(view.virtualShift())
                                                Virtual / Remote
                                            @else
                                                ${view.locationName()}
                                                @if(view.locationAddress() != null)
                                                    <br />${view.locationAddress()}
                                                @endif
                                            @endif
                                        </div>
                                    </td>
                                </tr>
                            </table>

                            @for(BookingLinkItem item : view.links())
                                <div style="margin:0 0 16px 0;padding:16px 18px;background-color:#FAF8F5;border:1px solid #E8E1D8;border-radius:8px;">
                                    @if(item.slotTitle() != null)
                                        <div style="margin-bottom:6px;font-size:15px;font-weight:600;">${item.slotTitle()}</div>
                                    @endif
                                    <div style="margin-bottom:4px;font-size:14px;line-height:1.5;"><strong>Date:</strong> ${item.dateRangeLabel()}</div>
                                    <div style="margin-bottom:4px;font-size:14px;line-height:1.5;"><strong>Time:</strong> ${item.timeRangeLabel()}</div>
                                    <div style="margin-bottom:14px;font-size:14px;line-height:1.5;"><strong>Group size:</strong> ${item.groupSize()} ${item.groupSize() == 1 ? "volunteer" : "volunteers"}</div>
                                    <a href="${item.manageUrl()}" style="display:inline-block;background-color:#4A2545;color:#FFFFFF;text-decoration:none;font-size:14px;font-weight:600;padding:12px 20px;border-radius:8px;">
                                        Manage or Cancel Signup
                                    </a>
                                    <p style="margin:12px 0 0 0;font-size:12px;line-height:1.5;color:#6E6761;word-break:break-all;">
                                        Or copy this link: ${item.manageUrl()}
                                    </p>
                                </div>
                            @endfor

                            <p style="margin:20px 0 0 0;font-size:13px;line-height:1.6;color:#4A4542;">
                                ${view.links().size() == 1 ? "This recovery link expires at" : "These recovery links expire at"} <strong>${view.expiresAtLabel()}</strong>.
                                Any earlier management links you still have will keep working.
                            </p>
                        </td>
                    </tr>
                    <tr>
                        <td style="padding:16px 24px;background-color:#FAF8F5;border-top:1px solid #E8E1D8;font-size:12px;color:#6E6761;">
                            Sent by Volunteer Monster. <a href="${view.directoryUrl()}" style="color:#4A2545;">Browse more opportunities</a>
                        </td>
                    </tr>
                </table>
            </td>
        </tr>
    </table>
</body>
</html>
