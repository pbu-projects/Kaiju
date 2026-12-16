@param lol.pbu.kaiju.notification.ReviewAssignedView view
<!DOCTYPE html>
<html lang="en">
<head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <title>${view.reassigned() ? "Project Review Reassigned" : "Project Review Assigned"}</title>
</head>
<body style="margin:0;padding:0;background-color:#F6F3EE;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,Helvetica,Arial,sans-serif;color:#231F20;">
    <table role="presentation" width="100%" cellspacing="0" cellpadding="0" style="background-color:#F6F3EE;padding:24px 12px;">
        <tr>
            <td align="center">
                <table role="presentation" width="100%" cellspacing="0" cellpadding="0" style="max-width:600px;background-color:#FFFFFF;border:1px solid #DBD3CA;border-radius:12px;overflow:hidden;">
                    <tr>
                        <td style="background-color:#4A2545;padding:20px 24px;color:#FFFFFF;">
                            <div style="font-size:13px;font-weight:600;letter-spacing:0.04em;text-transform:uppercase;opacity:0.9;">Volunteer Monster</div>
                            <h1 style="margin:6px 0 0 0;font-size:22px;line-height:1.3;font-weight:700;color:#FFFFFF;">
                                ${view.reassigned() ? "Project review reassigned" : "Project review assigned"}
                            </h1>
                        </td>
                    </tr>
                    <tr>
                        <td style="padding:24px;">
                            <p style="margin:0 0 16px 0;font-size:16px;line-height:1.5;">Hello,</p>
                            <p style="margin:0 0 20px 0;font-size:15px;line-height:1.6;">
                                The project <strong>${view.projectTitle()}</strong> has been
                                ${view.reassigned() ? "reassigned" : "assigned"} to <strong>${view.regionName()}</strong> for regional review.
                            </p>

                            <table role="presentation" width="100%" cellspacing="0" cellpadding="0" style="background-color:#FAF8F5;border:1px solid #E8E1D8;border-radius:8px;margin-bottom:20px;">
                                <tr>
                                    <td style="padding:16px 18px;font-size:14px;line-height:1.6;">
                                        <div style="margin-bottom:8px;"><strong>Project:</strong> ${view.projectTitle()}</div>
                                        <div style="margin-bottom:8px;"><strong>Organization:</strong> ${view.organizationName()}</div>
                                        <div style="margin-bottom:8px;"><strong>Region:</strong> ${view.regionName()}</div>
                                        <div><strong>Status:</strong> ${view.projectStatusLabel()}</div>
                                    </td>
                                </tr>
                            </table>

                            <p style="margin:0;font-size:14px;line-height:1.5;color:#4A4542;">
                                Please review this project in your regional queue when you have a moment.
                            </p>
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
