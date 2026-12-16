@param lol.pbu.kaiju.notification.OrgEndorsementView view
<!DOCTYPE html>
<html lang="en">
<head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <title>Organization Endorsement Updated</title>
</head>
<body style="margin:0;padding:0;background-color:#F6F3EE;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif;color:#231F20;">
    <table role="presentation" width="100%" cellspacing="0" cellpadding="0" style="background-color:#F6F3EE;padding:24px 12px;">
        <tr>
            <td align="center">
                <table role="presentation" width="100%" cellspacing="0" cellpadding="0" style="max-width:600px;background-color:#FFFFFF;border:1px solid #DBD3CA;border-radius:12px;overflow:hidden;">
                    <tr>
                        <td style="background-color:#4A2545;padding:20px 24px;color:#FFFFFF;">
                            <div style="font-size:13px;font-weight:600;letter-spacing:0.04em;text-transform:uppercase;opacity:0.9;">Volunteer Monster</div>
                            <h1 style="margin:6px 0 0 0;font-size:22px;line-height:1.3;font-weight:700;color:#FFFFFF;">Organization status updated</h1>
                        </td>
                    </tr>
                    <tr>
                        <td style="padding:24px;">
                            <p style="margin:0 0 16px 0;font-size:16px;line-height:1.5;">Hello,</p>
                            <p style="margin:0 0 20px 0;font-size:15px;line-height:1.6;">
                                The endorsement status for <strong>${view.organizationName()}</strong> has been updated.
                            </p>

                            <table role="presentation" width="100%" cellspacing="0" cellpadding="0" style="background-color:#FAF8F5;border:1px solid #E8E1D8;border-radius:8px;margin-bottom:20px;">
                                <tr>
                                    <td style="padding:16px 18px;font-size:14px;line-height:1.6;">
                                        <div style="margin-bottom:8px;"><strong>Organization:</strong> ${view.organizationName()}</div>
                                        <div style="margin-bottom:8px;"><strong>Previous status:</strong> ${view.previousStatusLabel()}</div>
                                        <div><strong>New status:</strong> ${view.newStatusLabel()}</div>
                                        @if(view.reason() != null)
                                            <div style="margin-top:10px;padding-top:10px;border-top:1px solid #E8E1D8;">
                                                <strong>Notes:</strong><br />
                                                <span style="white-space:pre-line;">${view.reason()}</span>
                                            </div>
                                        @endif
                                    </td>
                                </tr>
                            </table>
                        </td>
                    </tr>
                    <tr>
                        <td style="padding:16px 24px;background-color:#FAF8F5;border-top:1px solid #E8E1D8;font-size:12px;color:#6E6761;">
                            Sent by Volunteer Monster. <a href="${view.directoryUrl()}" style="color:#4A2545;">View project directory</a>
                        </td>
                    </tr>
                </table>
            </td>
        </tr>
    </table>
</body>
</html>
