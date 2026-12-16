@param lol.pbu.kaiju.notification.ProjectCancelledView view
<!DOCTYPE html>
<html lang="en">
<head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <title>Project Cancelled</title>
</head>
<body style="margin:0;padding:0;background-color:#F6F3EE;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif;color:#231F20;">
    <table role="presentation" width="100%" cellspacing="0" cellpadding="0" style="background-color:#F6F3EE;padding:24px 12px;">
        <tr>
            <td align="center">
                <table role="presentation" width="100%" cellspacing="0" cellpadding="0" style="max-width:600px;background-color:#FFFFFF;border:1px solid #DBD3CA;border-radius:12px;overflow:hidden;">
                    <tr>
                        <td style="background-color:#4A2545;padding:20px 24px;color:#FFFFFF;">
                            <div style="font-size:13px;font-weight:600;letter-spacing:0.04em;text-transform:uppercase;opacity:0.9;">Volunteer Monster</div>
                            <h1 style="margin:6px 0 0 0;font-size:22px;line-height:1.3;font-weight:700;color:#FFFFFF;">Project cancelled</h1>
                        </td>
                    </tr>
                    <tr>
                        <td style="padding:24px;">
                            <p style="margin:0 0 16px 0;font-size:16px;line-height:1.5;">Hello,</p>
                            <p style="margin:0 0 20px 0;font-size:15px;line-height:1.6;">
                                The project <strong>${view.projectTitle()}</strong> with
                                @if(view.organizationWebsiteUrl() != null)
                                    <a href="${view.organizationWebsiteUrl()}" style="color:#4A2545;text-decoration:underline;">${view.organizationName()}</a>
                                @else
                                    <strong>${view.organizationName()}</strong>
                                @endif
                                has been cancelled.
                            </p>

                            @if(view.customMessage() != null)
                                <table role="presentation" width="100%" cellspacing="0" cellpadding="0" style="background-color:#FAF8F5;border:1px solid #E8E1D8;border-radius:8px;margin-bottom:20px;">
                                    <tr>
                                        <td style="padding:16px 18px;font-size:14px;line-height:1.6;">
                                            <div style="margin-bottom:6px;"><strong>Message from the organizer:</strong></div>
                                            <div style="white-space:pre-line;">${view.customMessage()}</div>
                                        </td>
                                    </tr>
                                </table>
                            @endif

                            <p style="margin:0 0 16px 0;font-size:14px;line-height:1.5;color:#4A4542;">
                                Thank you for caring about your community. You can explore other ways to help in the project directory.
                            </p>
                            <a href="${view.directoryUrl()}" style="display:inline-block;background-color:#4A2545;color:#FFFFFF;text-decoration:none;font-size:14px;font-weight:600;padding:12px 20px;border-radius:8px;">
                                Browse Volunteer Opportunities
                            </a>
                        </td>
                    </tr>
                    <tr>
                        <td style="padding:16px 24px;background-color:#FAF8F5;border-top:1px solid #E8E1D8;font-size:12px;color:#6E6761;">
                            Sent by Volunteer Monster.
                        </td>
                    </tr>
                </table>
            </td>
        </tr>
    </table>
</body>
</html>
