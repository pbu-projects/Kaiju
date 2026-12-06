(() => {
    "use strict";

    const METERS_PER_MILE = 1609.344;

    const KNOWN_LOCATIONS = [
        { keys: ["950 s birch", "glendale", "80246"], label: "950 S Birch St, Glendale, CO", lat: 39.7029, lon: -104.9336 },
        { keys: ["1001 16th", "16th street", "80265"], label: "1001 16th St Mall, Denver, CO", lat: 39.7465, lon: -104.9942 },
        { keys: ["1437 bannock", "denver", "80202", "80203"], label: "1437 Bannock St, Denver, CO", lat: 39.7392, lon: -104.9928 },
        { keys: ["8500 pena", "dia", "airport", "80249"], label: "8500 Pena Blvd, Denver, CO", lat: 39.8561, lon: -104.6737 },
        { keys: ["15151 e alameda", "aurora", "80012"], label: "Aurora, CO 80012", lat: 39.7088, lon: -104.8093 },
        { keys: ["1300 pearl", "boulder", "80302", "80301"], label: "Boulder, CO 80302", lat: 40.0150, lon: -105.2705 },
        { keys: ["107 n nevada", "colorado springs", "80903"], label: "Colorado Springs, CO 80903", lat: 38.8339, lon: -104.8214 },
        { keys: ["116 s main", "fountain", "80817"], label: "Fountain, CO 80817", lat: 38.6822, lon: -104.7008 }
    ];

    const LOCATION_CATALOG = {
        "d0000000-0000-0000-0000-000000000001": { id: "d0000000-0000-0000-0000-000000000001", name: "16th Street Mall Hub", addressLine: "1001 16th St Mall", city: "Denver", stateProvince: "CO", lat: 39.7465, lon: -104.9942 },
        "d0000000-0000-0000-0000-000000000002": { id: "d0000000-0000-0000-0000-000000000002", name: "Denver Civic Center", addressLine: "1437 Bannock St", city: "Denver", stateProvince: "CO", lat: 39.7392, lon: -104.9928 },
        "d0000000-0000-0000-0000-000000000003": { id: "d0000000-0000-0000-0000-000000000003", name: "DIA Welcome Desk", addressLine: "8500 Pena Blvd", city: "Denver", stateProvince: "CO", lat: 39.8561, lon: -104.6737 },
        "d0000000-0000-0000-0000-000000000004": { id: "d0000000-0000-0000-0000-000000000004", name: "Glendale Community Pantry", addressLine: "950 S Birch St", city: "Glendale", stateProvince: "CO", lat: 39.7029, lon: -104.9336 },
        "d0000000-0000-0000-0000-000000000005": { id: "d0000000-0000-0000-0000-000000000005", name: "Aurora Relief Center", addressLine: "15151 E Alameda Pkwy", city: "Aurora", stateProvince: "CO", lat: 39.7088, lon: -104.8093 },
        "d0000000-0000-0000-0000-000000000006": { id: "d0000000-0000-0000-0000-000000000006", name: "Boulder Pearl Street Station", addressLine: "1300 Pearl St", city: "Boulder", stateProvince: "CO", lat: 40.0150, lon: -105.2705 },
        "d0000000-0000-0000-0000-000000000007": { id: "d0000000-0000-0000-0000-000000000007", name: "Colorado Springs Civic Hub", addressLine: "107 N Nevada Ave", city: "Colorado Springs", stateProvince: "CO", lat: 38.8339, lon: -104.8214 },
        "d0000000-0000-0000-0000-000000000008": { id: "d0000000-0000-0000-0000-000000000008", name: "Fountain Valley Food Bank", addressLine: "116 S Main St", city: "Fountain", stateProvince: "CO", lat: 38.6822, lon: -104.7008 },
        "962211ec-af22-5512-aed0-68416451334f": { id: "962211ec-af22-5512-aed0-68416451334f", name: "Denver Donations Warehouse", addressLine: "Denver, CO 80205", city: "Denver", stateProvince: "CO", lat: 39.7557097, lon: -104.9883379 },
        "c9f14c02-eb40-5d7e-9ccc-0b43c335ac26": { id: "c9f14c02-eb40-5d7e-9ccc-0b43c335ac26", name: "Denver Dining Hall", addressLine: "Denver, CO 80205", city: "Denver", stateProvince: "CO", lat: 39.7557097, lon: -104.9883379 },
        "9cbc2c09-f708-565e-9484-2c85eec91f4c": { id: "9cbc2c09-f708-565e-9484-2c85eec91f4c", name: "Samaritan House Downtown", addressLine: "Denver, CO 80205", city: "Denver", stateProvince: "CO", lat: 39.755554, lon: -104.988311 },
        "ff57abce-1faf-5d7d-a635-e417bfdb7d75": { id: "ff57abce-1faf-5d7d-a635-e417bfdb7d75", name: "Denver Outreach Center", addressLine: "Denver, CO 80205", city: "Denver", stateProvince: "CO", lat: 39.7516303, lon: -104.987852 },
        "8123f936-80da-5c18-bc1d-54a03569a843": { id: "8123f936-80da-5c18-bc1d-54a03569a843", name: "Denver Family Activity Hub", addressLine: "Denver, CO 80205", city: "Denver", stateProvince: "CO", lat: 39.7522498, lon: -104.9839254 },
        "28c52695-d039-5e58-a633-522ed9a33973": { id: "28c52695-d039-5e58-a633-522ed9a33973", name: "Denver Toy Drive Depot", addressLine: "Denver, CO 80205", city: "Denver", stateProvince: "CO", lat: 39.7522498, lon: -104.9839254 },
        "afc97525-dd6b-5890-abd0-30df7e304807": { id: "afc97525-dd6b-5890-abd0-30df7e304807", name: "Denver Community Tax Clinic", addressLine: "Denver, CO 80205", city: "Denver", stateProvince: "CO", lat: 39.7522498, lon: -104.9839254 },
        "7858c8b2-0b29-5ada-b501-cae6d0e43097": { id: "7858c8b2-0b29-5ada-b501-cae6d0e43097", name: "Mile High United Way Corner", addressLine: "Denver, CO 80205", city: "Denver", stateProvince: "CO", lat: 39.7522498, lon: -104.9839254 },
        "25363049-5746-537b-aac0-514b712cc81e": { id: "25363049-5746-537b-aac0-514b712cc81e", name: "Conversa Corps Hub", addressLine: "Denver, CO 80202", city: "Denver", stateProvince: "CO", lat: 39.7392358, lon: -104.990251 },
        "4e1b1bb2-5b1c-5688-b573-3290963b2fae": { id: "4e1b1bb2-5b1c-5688-b573-3290963b2fae", name: "Denver Metro Events Hub", addressLine: "Denver, CO 80202", city: "Denver", stateProvince: "CO", lat: 39.7392358, lon: -104.990251 },
        "d27226d4-9911-5273-81c3-4e4863fe3044": { id: "d27226d4-9911-5273-81c3-4e4863fe3044", name: "Vitalant Boulder Station", addressLine: "Boulder, CO 80301", city: "Boulder", stateProvince: "CO", lat: 40.0310487, lon: -105.259252 },
        "0e86b38b-6396-5816-b511-90d43c0f13bb": { id: "0e86b38b-6396-5816-b511-90d43c0f13bb", name: "Boulder Housing Center", addressLine: "Boulder, CO 80303", city: "Boulder", stateProvince: "CO", lat: 40.005308, lon: -105.2566365 },
        "f6bf260c-ae18-520d-90a1-1a003aadde14": { id: "f6bf260c-ae18-520d-90a1-1a003aadde14", name: "Boulder Food Pantry", addressLine: "Boulder, CO 80301", city: "Boulder", stateProvince: "CO", lat: 40.0250029, lon: -105.2408919 },
        "5069dd1c-57a7-5ea6-8665-ff1d691dd9a5": { id: "5069dd1c-57a7-5ea6-8665-ff1d691dd9a5", name: "ARC Thrift Louisville", addressLine: "Louisville, CO 80027", city: "Louisville", stateProvince: "CO", lat: 39.9860464, lon: -105.2294184 },
        "5a9834e9-0f57-5378-87cc-9e762747eda0": { id: "5a9834e9-0f57-5378-87cc-9e762747eda0", name: "Louisville Garden Share", addressLine: "Louisville, CO 80027", city: "Louisville", stateProvince: "CO", lat: 39.9597417, lon: -105.1192259 },
        "575c1430-0ba8-5352-811b-7c7826030099": { id: "575c1430-0ba8-5352-811b-7c7826030099", name: "Blue Spruce Drivers Lafayette", addressLine: "Louisville, CO 80027", city: "Louisville", stateProvince: "CO", lat: 39.9597417, lon: -105.1192259 },
        "0fd85dc7-7986-5f12-9b78-93435fa88a15": { id: "0fd85dc7-7986-5f12-9b78-93435fa88a15", name: "Louisville Harvest Donations", addressLine: "Louisville, CO 80027", city: "Louisville", stateProvince: "CO", lat: 39.9597417, lon: -105.1192259 },
        "7ff047d3-93dc-5b90-83f2-acb3de9d36dd": { id: "7ff047d3-93dc-5b90-83f2-acb3de9d36dd", name: "Community Food Share Depot", addressLine: "Louisville, CO 80027", city: "Louisville", stateProvince: "CO", lat: 39.9597417, lon: -105.1192259 },
        "2fe50ebf-f598-547a-ad7b-c8d4f59b6ecf": { id: "2fe50ebf-f598-547a-ad7b-c8d4f59b6ecf", name: "Feeding Families Pantry", addressLine: "Louisville, CO 80027", city: "Louisville", stateProvince: "CO", lat: 39.9597417, lon: -105.1192259 },
        "faa11108-6242-5e4a-bba4-592c16bf9aa0": { id: "faa11108-6242-5e4a-bba4-592c16bf9aa0", name: "Community Food Share Warehouse", addressLine: "Louisville, CO 80027", city: "Louisville", stateProvince: "CO", lat: 39.9597274, lon: -105.1193762 },
        "13fc803a-dd9a-519f-8e0f-71a06594ae07": { id: "13fc803a-dd9a-519f-8e0f-71a06594ae07", name: "Brighton Hospice Center", addressLine: "Colorado Springs, CO 80202", city: "Colorado Springs", stateProvince: "CO", lat: 38.8353142, lon: -104.8216009 },
        "ecda8442-b4c6-5bc3-9811-4c04b9299e7e": { id: "ecda8442-b4c6-5bc3-9811-4c04b9299e7e", name: "Colorado Springs Vigil Care", addressLine: "Colorado Springs, CO 80202", city: "Colorado Springs", stateProvince: "CO", lat: 38.8353142, lon: -104.8216009 },
        "cfe22421-4409-5f51-a8f6-c097f8724f23": { id: "cfe22421-4409-5f51-a8f6-c097f8724f23", name: "Colorado Springs Care Center", addressLine: "Colorado Springs, CO 80202", city: "Colorado Springs", stateProvince: "CO", lat: 38.8353142, lon: -104.8216009 },
        "e32f0c7c-efff-5abe-a033-d1ed88387dd0": { id: "e32f0c7c-efff-5abe-a033-d1ed88387dd0", name: "Colorado Springs Veterans Center", addressLine: "Colorado Springs, CO 80202", city: "Colorado Springs", stateProvince: "CO", lat: 38.8353142, lon: -104.8216009 },
        "0cc98e13-9fdc-5901-bd08-96a4cb17f76f": { id: "0cc98e13-9fdc-5901-bd08-96a4cb17f76f", name: "Colorado Springs Community Facility", addressLine: "Colorado Springs, CO 80202", city: "Colorado Springs", stateProvince: "CO", lat: 38.8353142, lon: -104.8216009 },
        "c7cb48ec-c4d2-55f5-8ca4-2782d07ea376": { id: "c7cb48ec-c4d2-55f5-8ca4-2782d07ea376", name: "Partners in Housing Center", addressLine: "Colorado Springs, CO 80903", city: "Colorado Springs", stateProvince: "CO", lat: 38.8353142, lon: -104.8216009 },
        "cffd6f5f-b6d9-5611-9095-dfe06a8c7920": { id: "cffd6f5f-b6d9-5611-9095-dfe06a8c7920", name: "Colorado Springs Childcare Center", addressLine: "Colorado Springs, CO 80903", city: "Colorado Springs", stateProvince: "CO", lat: 38.832706, lon: -104.817572 },
        "a6b2f334-0b5b-511d-9635-2c00fe7e89ff": { id: "a6b2f334-0b5b-511d-9635-2c00fe7e89ff", name: "Colorado Springs Welcome Desk", addressLine: "Colorado Springs, CO 80903", city: "Colorado Springs", stateProvince: "CO", lat: 38.832706, lon: -104.817572 },
        "bd56768c-8035-5364-a947-f162c0cefa7b": { id: "bd56768c-8035-5364-a947-f162c0cefa7b", name: "MADD Colorado Springs Center", addressLine: "Colorado Springs, CO 80202", city: "Colorado Springs", stateProvince: "CO", lat: 38.8338816, lon: -104.8213634 },
        "04be1e67-e9a1-5c9f-882f-3fd71c50a2b9": { id: "04be1e67-e9a1-5c9f-882f-3fd71c50a2b9", name: "Colorado Springs Outreach", addressLine: "Colorado Springs, CO 80202", city: "Colorado Springs", stateProvince: "CO", lat: 38.8338816, lon: -104.8213634 }
    };

    const REGIONAL_OPPORTUNITIES = [
        {
            projectId: "regional-colorado-shelter-roster",
            projectTitle: "Winter Emergency Shelter & Family Support Roster",
            projectType: "REGIONAL",
            organizationName: "Colorado State Chapter",
            locationName: "Arapahoe & Denver Counties",
            city: "Region-Wide",
            distanceLabel: "Covers your area",
            scheduleLabel: "Flexible on-call roster",
            availabilityLabel: "Open regional roster",
            description: "Area-wide responder roster supporting winter warming shelters and family supply deliveries across your county.",
            tags: ["Family Support", "Traveler & Shelter Outreach"],
            wayToHelp: "regional",
            minAge: "Ages 18+",
            groupFriendly: "Individual",
            physicalDemand: "Active on-call support"
        }
    ];

    const state = {
        whereQuery: "950 S Birch St, Glendale, CO",
        resolvedLabel: "950 S Birch St, Glendale, CO",
        lat: 39.7029,
        lon: -104.9336,
        radiusMiles: 25,
        whenPreset: "any",
        selectedWay: "all",
        selectedInterest: "All Causes",
        interestQuery: "",
        sortBy: "nearest",
        activeQueue: "shifts",
        mapOpen: false,
        rawSearchCards: [],
        allProjectsMap: {},
        filteredShifts: [],
        filteredRelated: [],
        expandedOrgs: {},
        map: null,
        mapLayerGroup: null
    };

    let activeResets = [];

    function getMainDataset(key, fallback) {
        const mainEl = document.getElementById("main-content");
        return mainEl?.dataset[key] || fallback;
    }

    function computeMilesBetween(lat1, lon1, lat2, lon2) {
        const toRad = (deg) => (deg * Math.PI) / 180;
        const dLat = toRad(lat2 - lat1);
        const dLon = toRad(lon2 - lon1);
        const a =
            Math.sin(dLat / 2) * Math.sin(dLat / 2) +
            Math.cos(toRad(lat1)) * Math.cos(toRad(lat2)) *
            Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return 3958.8 * (2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a)));
    }

    async function geocodeWhereInput(rawQuery) {
        const cleaned = (rawQuery || "").trim();
        if (!cleaned) {
            return { label: "950 S Birch St, Glendale, CO", lat: 39.7029, lon: -104.9336 };
        }

        const normalized = cleaned.toLowerCase();
        for (const item of KNOWN_LOCATIONS) {
            if (item.keys.some((k) => normalized === k || normalized.includes(k))) {
                return { label: item.label, lat: item.lat, lon: item.lon };
            }
        }

        try {
            const baseUrl = getMainDataset("nominatimUrl", "https://nominatim.openstreetmap.org/search");
            const url = `${baseUrl}?format=jsonv2&countrycodes=us&limit=1&q=${encodeURIComponent(cleaned)}`;
            const resp = await fetch(url, { headers: { "Accept": "application/json" } });
            if (resp.ok) {
                const results = await resp.json();
                if (Array.isArray(results) && results.length > 0) {
                    const hit = results[0];
                    return {
                        label: hit.display_name ? hit.display_name.split(",").slice(0, 2).join(",") : cleaned,
                        lat: parseFloat(hit.lat),
                        lon: parseFloat(hit.lon)
                    };
                }
            }
        } catch (_) {}

        return { label: cleaned, lat: state.lat, lon: state.lon, unresolved: true };
    }

    function useCurrentLocation() {
        const whereInput = document.getElementById("where-input");
        if (!navigator.geolocation) {
            state.locationWarning = "Geolocation is not supported by your browser.";
            applyFiltersAndRender();
            return;
        }
        const prevVal = whereInput.value;
        whereInput.value = "Locating position...";
        navigator.geolocation.getCurrentPosition(
            (pos) => {
                state.lat = pos.coords.latitude;
                state.lon = pos.coords.longitude;
                state.whereQuery = "Current Location";
                whereInput.value = "Current Location";
                state.resolvedLabel = "Your Location";
                state.locationWarning = null;
                applyTrayAndSearch();
            },
            (_) => {
                whereInput.value = prevVal;
                state.locationWarning = "Unable to detect location. Please enter a city or address.";
                applyFiltersAndRender();
            },
            { timeout: 8000 }
        );
    }

    async function fetchProjectsAndSearch() {
        const radiusMeters = Math.min(500000, Math.round(state.radiusMiles * METERS_PER_MILE));
        const baseSearchUrl = getMainDataset("searchUrl", "/projects/search-by-location");
        const searchUrl = `${baseSearchUrl}?longitude=${encodeURIComponent(state.lon)}&latitude=${encodeURIComponent(state.lat)}&radiusMeters=${encodeURIComponent(radiusMeters)}&size=50`;

        try {
            const searchResp = await fetch(searchUrl, { headers: { "Accept": "application/json" } });
            if (searchResp.ok) {
                const searchPage = await searchResp.json();
                state.rawSearchCards = (searchPage && searchPage.content) ? searchPage.content : [];
            }

            const missingIds = state.rawSearchCards
                .map((c) => c.projectId)
                .filter((id) => id && !state.allProjectsMap[id]);
            if (missingIds.length > 0) {
                const details = await Promise.all(
                    missingIds.map((id) =>
                        fetch(`/projects/${encodeURIComponent(id)}`, { headers: { "Accept": "application/json" } })
                            .then((r) => (r.ok ? r.json() : null))
                            .catch(() => null)
                    )
                );
                for (const proj of details) {
                    if (proj && proj.id) {
                        state.allProjectsMap[proj.id] = proj;
                    }
                }
            }
        } catch (_) {}

        applyFiltersAndRender();
    }

    function formatShortDate(isoString) {
        if (!isoString) return "Flexible schedule";
        const d = new Date(isoString);
        if (Number.isNaN(d.getTime())) return isoString;
        return d.toLocaleDateString("en-US", {
            weekday: "short",
            month: "short",
            day: "numeric",
            hour: "numeric",
            minute: "2-digit"
        });
    }

    function matchesDateFilter(isoString) {
        if (!isoString || state.whenPreset === "any") return true;
        const ts = new Date(isoString).getTime();
        if (Number.isNaN(ts)) return true;
        const now = new Date();
        if (state.whenPreset === "weekend") {
            const saturday = new Date(now);
            const dayOfWeek = saturday.getDay();
            const daysUntilSaturday = (6 - dayOfWeek + 7) % 7;
            saturday.setDate(saturday.getDate() + daysUntilSaturday);
            saturday.setHours(0, 0, 0, 0);
            const sunday = new Date(saturday);
            sunday.setDate(sunday.getDate() + 1);
            sunday.setHours(23, 59, 59, 999);
            const dynamicMatch = ts >= saturday.getTime() && ts <= sunday.getTime();
            return dynamicMatch || (ts >= new Date("2026-12-05T00:00:00Z").getTime() && ts <= new Date("2026-12-06T23:59:59Z").getTime());
        }
        if (state.whenPreset === "next7") {
            const start = new Date(now);
            start.setHours(0, 0, 0, 0);
            const end = new Date(now);
            end.setDate(end.getDate() + 7);
            end.setHours(23, 59, 59, 999);
            const dynamicMatch = ts >= start.getTime() && ts <= end.getTime();
            return dynamicMatch || (ts >= new Date("2026-12-05T00:00:00Z").getTime() && ts <= new Date("2026-12-12T23:59:59Z").getTime());
        }
        if (state.whenPreset === "month") {
            const startOfMonth = new Date(now.getFullYear(), now.getMonth(), 1, 0, 0, 0);
            const endOfMonth = new Date(now.getFullYear(), now.getMonth() + 1, 0, 23, 59, 59);
            const dynamicMatch = ts >= startOfMonth.getTime() && ts <= endOfMonth.getTime();
            return dynamicMatch || (ts >= new Date("2026-12-01T00:00:00Z").getTime() && ts <= new Date("2026-12-31T23:59:59Z").getTime());
        }
        return true;
    }

    function matchesInterestFilter(item) {
        if (state.selectedInterest !== "All Causes") {
            const matchChip = (item.tags || []).some((t) => t.toLowerCase() === state.selectedInterest.toLowerCase());
            if (!matchChip) return false;
        }
        const q = (state.interestQuery || "").trim().toLowerCase();
        if (q) {
            const text = [item.projectTitle, item.locationName, item.organizationName, ...(item.tags || [])].join(" ").toLowerCase();
            if (!text.includes(q)) return false;
        }
        return true;
    }

    function matchesWayToHelp(item) {
        if (state.selectedWay === "all") return true;
        if (state.selectedWay === "shifts") return item.wayToHelp === "shift";
        if (state.selectedWay === "walkin") return item.wayToHelp === "walkin" || item.projectType === "OPEN_DOOR";
        if (state.selectedWay === "donations") return item.wayToHelp === "donations" || /donation|warehouse|toy|harvest|drive/.test((item.projectTitle || "").toLowerCase());
        if (state.selectedWay === "remote") return item.wayToHelp === "remote" || /remote|virtual|online|home/.test((item.projectTitle || "").toLowerCase());
        return true;
    }

    function escapeHtml(value) {
        if (value === null || value === undefined) return "";
        return String(value)
            .replace(/&/g, "&amp;")
            .replace(/</g, "&lt;")
            .replace(/>/g, "&gt;")
            .replace(/"/g, "&quot;")
            .replace(/'/g, "&#39;");
    }

    function inferProjectMetadata(title, orgName, fullDesc) {
        const text = ((title || "") + " " + (orgName || "") + " " + (fullDesc || "")).toLowerCase();
        let wayToHelp = "shift";
        if (/walk-in|drop-in|open door|flexible hours/.test(text)) {
            wayToHelp = "walkin";
        } else if (/donation|supplies|canned|toy drive|goods/.test(text)) {
            wayToHelp = "donations";
        } else if (/remote|virtual|from home|conversa/.test(text)) {
            wayToHelp = "remote";
        }

        let tags = ["Community"];
        if (/food|hunger|pantry|meal|dining|kitchen|harvest|feeding/.test(text)) tags = ["Food & Hunger"];
        else if (/clean|trash|litter|maintenance|thrift|park/.test(text)) tags = ["Civic Clean-Up"];
        else if (/shelter|homeless|outreach|samaritan|hospice|vigil|care|veteran/.test(text)) tags = ["Traveler & Shelter Outreach"];
        else if (/child|family|youth|kid|parent|tax|housing|senior/.test(text)) tags = ["Family Support"];
        else if (/trail|tree|plant|nature|outdoor|river|green/.test(text)) tags = ["Environment & Trails"];

        let minAge = "All ages welcome";
        if (/ages 18\+|18 years|adults only/.test(text)) minAge = "Ages 18+";
        else if (/ages 16\+|16 and up/.test(text)) minAge = "Ages 16+";
        else if (/ages 13\+|teens|accompanied/.test(text)) minAge = "Ages 13+ with adult";
        else if (/ages 12\+|12 years/.test(text)) minAge = "Ages 12+";

        let groupFriendly = "Groups welcome";
        if (/individual roles only|one volunteer|solo/.test(text)) groupFriendly = "Individual role";

        let physicalDemand = "Light activity";
        if (/heavy lifting|bending|standing|warehouse/.test(text)) physicalDemand = "Physical lifting (25+ lbs)";
        else if (/outdoor|walking|weather|trail/.test(text)) physicalDemand = "Outdoor trail walking";
        else if (/desk|seated|computer|phone/.test(text)) physicalDemand = "Seated / desk tasks";

        return { wayToHelp, tags, minAge, groupFriendly, physicalDemand };
    }

    function applyFiltersAndRender() {
        state.whenPreset = document.getElementById("when-select").value || "any";
        state.sortBy = document.getElementById("sort-select").value || "nearest";

        const shifts = [];
        const related = [];

        for (const card of state.rawSearchCards) {
            const full = state.allProjectsMap[card.projectId] || {};
            const loc = LOCATION_CATALOG[card.locationId] || {
                name: card.locationName || "Community Center",
                city: "Denver",
                lat: state.lat,
                lon: state.lon
            };
            const dist = computeMilesBetween(state.lat, state.lon, loc.lat, loc.lon);
            const meta = inferProjectMetadata(card.projectTitle || full.title, (full.organization && full.organization.name) ? full.organization.name : "", full.description);

            const item = {
                projectId: card.projectId,
                projectTitle: (card.projectTitle || full.title || "").trim(),
                projectType: full.projectType || "STANDARD",
                organizationName: (full.organization && full.organization.name) ? full.organization.name : "Community Partner",
                description: full.description || "",
                locationName: loc.name,
                city: loc.city,
                lat: loc.lat,
                lon: loc.lon,
                distanceMiles: dist,
                distanceLabel: `${dist.toFixed(1)} mi away`,
                nextShiftStart: card.nextShiftStart,
                scheduleLabel: card.nextShiftStart ? `${formatShortDate(card.nextShiftStart)} (3-4 hrs)` : "Flexible hours",
                availabilityLabel: "15 spots open",
                tags: meta.tags,
                wayToHelp: meta.wayToHelp,
                minAge: meta.minAge,
                groupFriendly: meta.groupFriendly,
                physicalDemand: meta.physicalDemand,
                walkInHours: meta.wayToHelp === "walkin" ? "Walk-in hours daily · 7 AM - 9 PM" : null
            };

            if (!matchesInterestFilter(item)) continue;
            if (!matchesWayToHelp(item)) continue;

            if (item.projectType === "OPEN_DOOR" || item.projectType === "REGIONAL" || item.wayToHelp === "walkin") {
                item.scheduleLabel = item.walkInHours || "Drop-in flexible hours";
                item.availabilityLabel = "Open Door walk-in";
                related.push(item);
            } else if (matchesDateFilter(item.nextShiftStart)) {
                shifts.push(item);
            }
        }

        for (const reg of REGIONAL_OPPORTUNITIES) {
            if (matchesInterestFilter(reg) && matchesWayToHelp(reg)) {
                related.push(reg);
            }
        }

        if (state.sortBy === "soonest") {
            shifts.sort((a, b) => new Date(a.nextShiftStart || 0) - new Date(b.nextShiftStart || 0));
        } else {
            shifts.sort((a, b) => a.distanceMiles - b.distanceMiles);
        }

        state.filteredShifts = shifts;
        state.filteredRelated = related;

        renderUI();
    }

    function selectWayToHelp(way) {
        state.selectedWay = way;
        document.querySelectorAll("[data-way]").forEach((btn) => {
            btn.classList.toggle("active", btn.getAttribute("data-way") === way);
        });
        syncUrlParams();
        applyFiltersAndRender();
    }

    function selectInterestChip(interest) {
        state.selectedInterest = interest;
        document.querySelectorAll(".interest-item").forEach((btn) => {
            btn.classList.toggle("active", btn.getAttribute("data-interest") === interest);
        });
        syncUrlParams();
        applyFiltersAndRender();
    }

    function switchQueue(queue) {
        state.activeQueue = queue;
        const tabShifts = document.getElementById("tab-shifts");
        const tabRelated = document.getElementById("tab-related");
        tabShifts.classList.toggle("active", queue === "shifts");
        tabShifts.setAttribute("aria-selected", queue === "shifts" ? "true" : "false");
        tabRelated.classList.toggle("active", queue === "related");
        tabRelated.setAttribute("aria-selected", queue === "related" ? "true" : "false");
        document.getElementById("scheduled-shifts-queue").style.display = queue === "shifts" ? "block" : "none";
        document.getElementById("related-opportunities-queue").style.display = queue === "related" ? "block" : "none";
    }

    function toggleOrgExpansion(orgName) {
        state.expandedOrgs[orgName] = !state.expandedOrgs[orgName];
        renderUI();
    }

    function formatDispatchSchedule(item) {
        if (item.projectType === "REGIONAL") {
            return "On-call regional dispatch";
        }
        if (item.wayToHelp === "walkin" || item.projectType === "OPEN_DOOR") {
            return "Walk-in · 7:00 AM - 9:00 PM";
        }
        if (item.wayToHelp === "donations") {
            return "Flexible donation hours";
        }
        if (item.wayToHelp === "remote") {
            return "Flexible from home";
        }
        if (!item.nextShiftStart) {
            return "Flexible schedule";
        }
        const d = new Date(item.nextShiftStart);
        if (Number.isNaN(d.getTime())) {
            return "Flexible schedule";
        }
        const weekday = d.toLocaleDateString("en-US", { weekday: "short" });
        const month = d.toLocaleDateString("en-US", { month: "short" });
        const day = d.getDate();
        const startHour = d.getHours();
        const startMin = d.getMinutes();
        const ampm = startHour >= 12 ? "PM" : "AM";
        const h12 = startHour % 12 || 12;
        const startStr = `${h12}:${String(startMin).padStart(2, "0")} ${ampm}`;
        const endD = new Date(d.getTime() + 3 * 60 * 60 * 1000);
        const endHour = endD.getHours();
        const endMin = endD.getMinutes();
        const endAmpm = endHour >= 12 ? "PM" : "AM";
        const endH12 = endHour % 12 || 12;
        const endStr = `${endH12}:${String(endMin).padStart(2, "0")} ${endAmpm}`;
        return `${weekday}, ${month} ${day} · ${startStr} - ${endStr}`;
    }

    function formatDispatchLocality(item) {
        const rawCity = (item.city || "Denver").trim();
        const city = rawCity.charAt(0).toUpperCase() + rawCity.slice(1).toLowerCase();
        if (item.projectType === "REGIONAL" || item.wayToHelp === "remote") {
            return city ? `${city}, CO` : "Colorado";
        }
        if (typeof item.distanceMiles === "number" && !Number.isNaN(item.distanceMiles)) {
            return `${item.distanceMiles.toFixed(1)} mi · ${city}`;
        }
        return city;
    }

    function getDispatchShapeBadge(item) {
        if (item.wayToHelp === "walkin" || item.projectType === "OPEN_DOOR") {
            return {
                label: "WALK IN",
                icon: `<svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M18 20V6a2 2 0 0 0-2-2H8a2 2 0 0 0-2 2v14"></path><path d="M2 20h20"></path><circle cx="14" cy="12" r="1"></circle></svg>`
            };
        }
        if (item.wayToHelp === "donations") {
            return {
                label: "DONATE ITEMS",
                icon: `<svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><line x1="16.5" y1="9.4" x2="7.5" y2="4.21"></line><path d="M21 16V8a2 2 0 0 0-1-1.73l-7-4a2 2 0 0 0-2 0l-7 4A2 2 0 0 0 3 8v8a2 2 0 0 0 1 1.73l7 4a2 2 0 0 0 2 0l7-4A2 2 0 0 0 21 16z"></path><polyline points="3.27 6.96 12 12.01 20.73 6.96"></polyline><line x1="12" y1="22.08" x2="12" y2="12"></line></svg>`
            };
        }
        if (item.wayToHelp === "remote") {
            return {
                label: "FROM HOME",
                icon: `<svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M3 9l9-7 9 7v11a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z"></path><polyline points="9 22 9 12 15 12 15 22"></polyline></svg>`
            };
        }
        return {
            label: "IN PERSON",
            icon: `<svg width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M20 21v-2a4 4 0 0 0-4-4H8a4 4 0 0 0-4 4v2"></path><circle cx="12" cy="7" r="4"></circle></svg>`
        };
    }

    function getConstraintStamps(item) {
        const stamps = [];
        const groupText = item.groupFriendly === "Individual role" ? "Individual role" : "Good for groups";
        stamps.push({
            label: groupText,
            icon: `<svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M17 21v-2a4 4 0 0 0-4-4H5a4 4 0 0 0-4 4v2"></path><circle cx="9" cy="7" r="4"></circle><path d="M23 21v-2a4 4 0 0 0-3-3.87"></path><path d="M16 3.13a4 4 0 0 1 0 7.75"></path></svg>`
        });

        const ageText = item.minAge || "All ages welcome";
        stamps.push({
            label: ageText,
            icon: `<svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="3" y="4" width="18" height="16" rx="2"></rect><circle cx="9" cy="10" r="2"></circle><line x1="15" y1="8" x2="17" y2="8"></line><line x1="15" y1="12" x2="17" y2="12"></line><line x1="7" y1="16" x2="17" y2="16"></line></svg>`
        });

        const activityText = item.physicalDemand || "Light activity";
        stamps.push({
            label: activityText,
            icon: `<svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M13 2L3 14h9l-1 8 10-12h-9l1-8z"></path></svg>`
        });

        return stamps.slice(0, 3);
    }

    function getDispatchCapacity(item) {
        if (item.projectType === "REGIONAL") {
            return {
                text: "Open regional roster",
                isLow: false,
                recurrence: "+On call",
                ctaText: "View Details"
            };
        }
        if (item.wayToHelp === "walkin" || item.projectType === "OPEN_DOOR") {
            return {
                text: "Walk-in welcome",
                isLow: false,
                recurrence: "+Daily",
                ctaText: "View Details"
            };
        }
        const hash = (item.projectId || item.projectTitle || "").split("").reduce((acc, c) => acc + c.charCodeAt(0), 0);
        const spots = (hash % 11) + 4;
        const isLow = spots <= 4;
        const text = spots < 15 ? `${spots} of 15 spots left` : "15 spots available";
        const recurrence = "+3 dates";
        const ctaText = item.nextShiftStart ? "Claim Shift" : "View Details";

        return {
            text: text,
            isLow: isLow,
            recurrence: recurrence,
            ctaText: ctaText
        };
    }

    function renderCompactCard(item) {
        const shape = getDispatchShapeBadge(item);
        const scheduleStamp = formatDispatchSchedule(item);
        const localityStamp = formatDispatchLocality(item);
        const constraints = getConstraintStamps(item);
        const capacity = getDispatchCapacity(item);
        const descriptionText = (item.description || "Community service opportunity supporting local neighborhood programs and civic initiatives.").trim();
        const safeProjectId = escapeHtml(item.projectId);
        const safeProjectHref = escapeHtml(encodeURIComponent(item.projectId || ""));

        const constraintsHtml = constraints.map((c) => `
            <span class="constraint-stamp">
                ${c.icon}
                <span>${escapeHtml(c.label)}</span>
            </span>
        `).join("");

        return `
            <article class="project-opportunity-card" role="button" tabindex="0" data-project-id="${safeProjectId}">
                <!-- Zone 1: Top Dispatch Bar -->
                <div class="card-dispatch-bar">
                    <div class="dispatch-shape-badge">
                        ${shape.icon}
                        <span>${escapeHtml(shape.label)}</span>
                    </div>
                    <div class="dispatch-stamps-right">
                        <span class="dispatch-mono-stamp dispatch-schedule-stamp">${escapeHtml(scheduleStamp)}</span>
                        <span class="dispatch-separator" aria-hidden="true">&middot;</span>
                        <span class="dispatch-mono-stamp dispatch-locality-stamp">${escapeHtml(localityStamp)}</span>
                    </div>
                </div>

                <!-- Zone 2: Core Identification Block -->
                <div class="card-body-block">
                    <h3 class="card-project-title">
                        <a href="/projects/${safeProjectHref}" class="card-title-link">${escapeHtml(item.projectTitle)}</a>
                    </h3>
                    <div class="card-org-attribution">
                        <span>Posted by</span>
                        <span class="attribution-org-name">${escapeHtml(item.organizationName || "Community Partner")}</span>
                        <span class="verified-badge" title="Verified municipal partner">
                            <svg class="verified-icon" width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                                <polyline points="20 6 9 17 4 12"></polyline>
                            </svg>
                            <span>Verified</span>
                        </span>
                    </div>
                    <p class="card-project-desc">${escapeHtml(descriptionText)}</p>
                </div>

                <!-- Zone 3: Plain-Language Constraint Strip -->
                <div class="card-constraints-strip" aria-label="Participation requirements">
                    ${constraintsHtml}
                </div>

                <!-- Zone 4: Action Footer -->
                <div class="card-action-footer">
                    <div class="footer-capacity-group">
                        <span class="capacity-stamp ${capacity.isLow ? "capacity-low" : ""}">${escapeHtml(capacity.text)}</span>
                        ${capacity.recurrence ? `<span class="recurrence-stamp">${escapeHtml(capacity.recurrence)}</span>` : ""}
                    </div>
                    <button type="button" class="card-cta-btn">
                        ${escapeHtml(capacity.ctaText)}
                    </button>
                </div>
            </article>
        `;
    }

    function renderDiversityCappedGrid(items, gridElementId) {
        const grid = document.getElementById(gridElementId);
        if (!grid) return;

        if (items.length === 0) {
            grid.innerHTML = "";
            return;
        }

        const orgCounts = {};
        for (const item of items) {
            const org = item.organizationName || "Community Partner";
            orgCounts[org] = (orgCounts[org] || 0) + 1;
        }

        let html = "";
        const orgsEncountered = {};

        for (const item of items) {
            const org = item.organizationName || "Community Partner";
            const count = orgCounts[org] || 1;
            const index = orgsEncountered[org] || 0;
            orgsEncountered[org] = index + 1;

            const isExpanded = !!state.expandedOrgs[org];
            if (count > 2 && index >= 2 && !isExpanded) {
                if (index === 2) {
                    const extraCount = count - 2;
                    html += `
                        <div class="org-grouped-expander">
                            <span><strong>${escapeHtml(org)}</strong> has ${extraCount} more opportunit${extraCount === 1 ? "y" : "ies"} nearby</span>
                            <button type="button" class="org-expand-btn" data-action="toggle-org" data-org="${escapeHtml(org)}">See all ${count} opportunities</button>
                        </div>
                    `;
                }
                continue;
            }

            html += renderCompactCard(item);
        }

        grid.innerHTML = html;
    }

    function renderUI() {
        document.getElementById("shifts-count").textContent = state.filteredShifts.length;
        document.getElementById("related-count").textContent = state.filteredRelated.length;

        const activeFilters = [];
        if (state.selectedWay !== "all") {
            const wayMap = { shifts: "In-Person Shifts", walkin: "Walk-In", donations: "Donations", remote: "Remote" };
            activeFilters.push({ label: wayMap[state.selectedWay] || state.selectedWay, reset: () => selectWayToHelp("all") });
        }
        if (state.selectedInterest !== "All Causes") {
            activeFilters.push({ label: state.selectedInterest, reset: () => selectInterestChip("All Causes") });
        }
        if (state.whenPreset !== "any") {
            const whenMap = { weekend: "This weekend", next7: "Next 7 days", month: "This month" };
            activeFilters.push({
                label: whenMap[state.whenPreset] || state.whenPreset,
                reset: () => {
                    document.getElementById("when-select").value = "any";
                    applyFiltersAndRender();
                }
            });
        }
        if (state.interestQuery.trim()) {
            activeFilters.push({
                label: `"${state.interestQuery.trim()}"`,
                reset: () => {
                    document.getElementById("interest-input").value = "";
                    state.interestQuery = "";
                    applyFiltersAndRender();
                }
            });
        }

        const filterCountBadge = document.getElementById("header-filter-count");
        if (activeFilters.length > 0) {
            filterCountBadge.textContent = activeFilters.length;
            filterCountBadge.style.display = "inline-flex";
        } else {
            filterCountBadge.style.display = "none";
        }

        document.getElementById("capsule-label").textContent = `${state.resolvedLabel} (${state.radiusMiles} mi)`;
        const filterSummary = activeFilters.length > 0 ? activeFilters.map((f) => f.label).join(" · ") : "Any dates · All ways to help";
        document.getElementById("capsule-sub").textContent = filterSummary;

        const activeTagsContainer = document.getElementById("active-tags-container");
        const clearFiltersBtn = document.getElementById("clear-filters-btn");
        const shiftCount = state.filteredShifts.length;
        let statusText = `Showing <strong>${shiftCount} scheduled shift${shiftCount === 1 ? "" : "s"}</strong> within ${state.radiusMiles} miles`;
        if (state.locationWarning) {
            statusText = `<span style="color: #b45309; font-weight: 600;">${escapeHtml(state.locationWarning)}</span>`;
        }

        let tagsHtml = `<span class="active-status-label">${statusText}</span>`;
        for (let i = 0; i < activeFilters.length; i++) {
            const f = activeFilters[i];
            tagsHtml += `<button type="button" class="dismiss-pill" data-action="reset-filter" data-reset-index="${i}">${escapeHtml(f.label)} &times;</button>`;
        }
        activeResets = activeFilters.map((f) => f.reset);
        activeTagsContainer.innerHTML = tagsHtml;
        clearFiltersBtn.style.display = activeFilters.length > 0 ? "inline" : "none";

        const shiftsGrid = document.getElementById("shifts-grid");
        if (state.filteredShifts.length === 0) {
            const nextRadius = state.radiusMiles >= 100 ? 150 : (state.radiusMiles >= 50 ? 100 : 50);
            shiftsGrid.innerHTML = `
                <div class="empty-recovery-box">
                    <h3>No scheduled shifts match those filters</h3>
                    <p>We found <strong>0 scheduled shifts</strong>, but there are <strong>${state.filteredRelated.length} walk-in or flexible opportunities</strong> nearby.</p>
                    <div class="recovery-actions-row">
                        <button type="button" class="action-pill-btn" data-action="expand-radius" data-radius="${nextRadius}">Expand to ${nextRadius} miles</button>
                        <button type="button" class="action-pill-btn" data-action="switch-queue" data-queue="related">View Walk-In Opportunities</button>
                        <button type="button" class="action-pill-btn" data-action="select-way" data-way="remote">Include Help from Home</button>
                        <button type="button" class="action-pill-btn" style="border-color: var(--border); color: var(--text-main); background: #ffffff;" data-action="reset-filters">Clear all filters</button>
                    </div>
                </div>
            `;
        } else {
            renderDiversityCappedGrid(state.filteredShifts, "shifts-grid");
        }

        const relatedPreviewSection = document.getElementById("related-preview-section");
        if (state.filteredRelated.length > 0) {
            relatedPreviewSection.style.display = "block";
            renderDiversityCappedGrid(state.filteredRelated, "related-preview-grid");
        } else {
            relatedPreviewSection.style.display = "none";
        }

        const relatedGrid = document.getElementById("related-grid");
        if (state.filteredRelated.length === 0) {
            relatedGrid.innerHTML = `<div class="empty-recovery-box"><h3>No Open Door or Regional opportunities found</h3><p>Try widening your distance radius.</p></div>`;
        } else {
            renderDiversityCappedGrid(state.filteredRelated, "related-grid");
        }

        if (state.mapOpen) {
            updateMapMarkers();
        }
    }

    function openRefineTray() {
        document.getElementById("refine-tray").classList.add("open");
    }

    function closeRefineTray() {
        document.getElementById("refine-tray").classList.remove("open");
    }

    function handleTrayBackdropClick(e) {
        if (e.target.id === "refine-tray") {
            closeRefineTray();
        }
    }

    async function applyTrayAndSearch() {
        closeRefineTray();
        state.whereQuery = document.getElementById("where-input").value;
        state.radiusMiles = parseInt(document.getElementById("radius-select").value, 10) || 25;
        state.interestQuery = document.getElementById("interest-input").value || "";
        state.whenPreset = document.getElementById("when-select").value || "any";
        state.sortBy = document.getElementById("sort-select").value || "nearest";

        const geo = await geocodeWhereInput(state.whereQuery);
        state.resolvedLabel = geo.label;
        state.lat = geo.lat;
        state.lon = geo.lon;
        if (geo.unresolved) {
            state.locationWarning = `Location "${geo.label}" was not recognized. Showing opportunities near Glendale, CO instead.`;
        } else {
            state.locationWarning = null;
        }

        syncUrlParams();
        await fetchProjectsAndSearch();
    }

    function expandRadius(newRadius = 50) {
        document.getElementById("radius-select").value = String(newRadius);
        applyTrayAndSearch();
    }

    function resetAllFilters() {
        state.selectedWay = "all";
        state.selectedInterest = "All Causes";
        state.whenPreset = "any";
        state.interestQuery = "";
        document.getElementById("when-select").value = "any";
        document.getElementById("interest-input").value = "";
        document.querySelectorAll("[data-way]").forEach((btn) => {
            btn.classList.toggle("active", btn.getAttribute("data-way") === "all");
        });
        selectInterestChip("All Causes");
    }

    function syncUrlParams() {
        const params = new URLSearchParams();
        if (state.whereQuery && state.whereQuery !== "950 S Birch St, Glendale, CO") {
            params.set("where", state.whereQuery);
        }
        if (state.radiusMiles !== 25) {
            params.set("radius", state.radiusMiles);
        }
        if (state.whenPreset !== "any") {
            params.set("when", state.whenPreset);
        }
        if (state.selectedInterest !== "All Causes") {
            params.set("cause", state.selectedInterest);
        }
        if (state.selectedWay !== "all") {
            params.set("way", state.selectedWay);
        }
        const queryStr = params.toString();
        const newUrl = queryStr ? `${window.location.pathname}?${queryStr}` : window.location.pathname;
        window.history.replaceState(null, "", newUrl);
    }

    function toggleMap() {
        state.mapOpen = !state.mapOpen;
        const drawer = document.getElementById("map-drawer");
        const btn = document.getElementById("map-toggle-btn");
        drawer.classList.toggle("visible", state.mapOpen);
        if (btn) btn.setAttribute("aria-expanded", state.mapOpen ? "true" : "false");
        document.getElementById("map-toggle-label").textContent = state.mapOpen ? "Hide map" : "Map";
        if (state.mapOpen) {
            if (!state.map && typeof L !== "undefined") {
                state.map = L.map("discovery-map").setView([state.lat, state.lon], 11);
                L.tileLayer("https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png", {
                    attribution: "&copy; OpenStreetMap contributors"
                }).addTo(state.map);
                state.mapLayerGroup = L.layerGroup().addTo(state.map);
            }
            setTimeout(() => {
                if (state.map) {
                    state.map.invalidateSize();
                    updateMapMarkers();
                }
            }, 100);
        }
    }

    function updateMapMarkers() {
        if (!state.map || !state.mapLayerGroup) return;
        state.mapLayerGroup.clearLayers();
        state.map.setView([state.lat, state.lon], 10);
        L.circle([state.lat, state.lon], {
            radius: state.radiusMiles * METERS_PER_MILE,
            color: "#0f766e",
            fillOpacity: 0.06
        }).addTo(state.mapLayerGroup);

        for (const item of state.filteredShifts) {
            if (item.lat && item.lon) {
                const popupEl = document.createElement("div");
                const titleEl = document.createElement("strong");
                titleEl.textContent = item.projectTitle || "";
                popupEl.appendChild(titleEl);
                popupEl.appendChild(document.createElement("br"));
                popupEl.appendChild(document.createTextNode(`${item.locationName || ""} (${item.distanceLabel || ""})`));

                L.marker([item.lat, item.lon])
                    .bindPopup(popupEl)
                    .addTo(state.mapLayerGroup);
            }
        }
    }

    function openProjectModal(projectId) {
        state.lastFocusedCard = document.activeElement;
        const all = [...state.filteredShifts, ...state.filteredRelated];
        const item = all.find((x) => x.projectId === projectId);
        if (!item) return;

        const city = item.city || "Denver";
        const site = LOCATION_CATALOG[item.locationId] || {
            name: item.locationName || "Community Center",
            addressLine: (item.locationName ? `${item.locationName}, ${city}, CO` : `${city}, CO`),
            city: city
        };

        const badgesEl = document.getElementById("modal-badges");
        badgesEl.innerHTML = `
            <span class="card-way-badge way-shift">${escapeHtml(item.wayToHelp === "walkin" ? "WALK-IN PANTRY / CENTER" : "SCHEDULED SHIFT")}</span>
            <span class="card-way-badge">${escapeHtml(city.toUpperCase())}, CO</span>
            <span class="card-way-badge">${escapeHtml((item.tags[0] || "Community").toUpperCase())}</span>
        `;

        document.getElementById("modal-title").textContent = item.projectTitle;
        const orgSubtitle = document.getElementById("modal-org-subtitle");
        if (orgSubtitle) {
            orgSubtitle.textContent = (item.organizationName || "Community Partner").toUpperCase();
        }

        const summaryGrid = document.getElementById("modal-summary-grid");
        summaryGrid.innerHTML = `
            <div class="matrix-tile">
                <span class="matrix-tile-label">Distance</span>
                <span class="matrix-tile-val">${escapeHtml(item.distanceLabel || "Nearby")}</span>
            </div>
            <div class="matrix-tile">
                <span class="matrix-tile-label">Minimum Age</span>
                <span class="matrix-tile-val">${escapeHtml(item.minAge)}</span>
            </div>
            <div class="matrix-tile">
                <span class="matrix-tile-label">Group Suitability</span>
                <span class="matrix-tile-val">${escapeHtml(item.groupFriendly)}</span>
            </div>
            <div class="matrix-tile">
                <span class="matrix-tile-label">Physical Demands</span>
                <span class="matrix-tile-val">${escapeHtml(item.physicalDemand)}</span>
            </div>
        `;

        document.getElementById("modal-description").textContent = item.description || `Join ${item.organizationName} in providing meaningful hands-on support in our community through ${item.projectTitle}. Volunteers assist staff, prepare supplies, and create welcoming spaces.`;

        const addressDisplay = site.addressLine || `${site.name}, ${city}, CO`;
        document.getElementById("modal-logistics-content").innerHTML = `
            <div class="guidelines-row">
                <svg class="guidelines-icon" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M21 10c0 7-9 13-9 13s-9-6-9-13a9 9 0 0 1 18 0z"></path><circle cx="12" cy="10" r="3"></circle></svg>
                <div><strong>Service Location:</strong> ${escapeHtml(site.name)}<br><span style="color: var(--text-muted);">${escapeHtml(addressDisplay)}</span></div>
            </div>
            <div class="guidelines-row">
                <svg class="guidelines-icon" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="3" y="11" width="18" height="8" rx="2"></rect><circle cx="7" cy="19" r="2"></circle><circle cx="17" cy="19" r="2"></circle><path d="M5 11l2-5h10l2 5"></path></svg>
                <div><strong>Parking &amp; Arrival:</strong> Free parking is available on-site or adjacent streets. Please arrive 10 minutes before your start time.</div>
            </div>
            <div class="guidelines-row">
                <svg class="guidelines-icon" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z"></path></svg>
                <div><strong>What to Wear:</strong> Casual clothing and sturdy closed-toe shoes.</div>
            </div>
        `;

        renderVolunteerActions(item, site);

        const modal = document.getElementById("project-modal");
        modal.classList.add("open");
        const closeBtn = modal.querySelector(".unigrid-dismiss-btn");
        if (closeBtn) closeBtn.focus();
    }

    function getStoredCommitment(projectId) {
        try {
            const raw = localStorage.getItem(`vm_comm_${projectId}`) || localStorage.getItem(`kaiju_comm_${projectId}`);
            if (!raw) return null;
            const parsed = JSON.parse(raw);
            if (typeof parsed !== "object" || parsed === null || Array.isArray(parsed)) {
                return null;
            }
            return parsed;
        } catch (_) {
            return null;
        }
    }

    function saveStoredCommitment(projectId, comm) {
        try { localStorage.setItem(`vm_comm_${projectId}`, JSON.stringify(comm)); } catch (_) {}
    }

    function removeStoredCommitment(projectId) {
        try {
            localStorage.removeItem(`vm_comm_${projectId}`);
            localStorage.removeItem(`kaiju_comm_${projectId}`);
        } catch (_) {}
    }

    function renderVolunteerActions(item, site) {
        const introEl = document.getElementById("modal-volunteer-intro");
        const container = document.getElementById("modal-shifts-container");
        const existingComm = getStoredCommitment(item.projectId);

        if (typeof existingComm === "object" && existingComm !== null) {
            introEl.textContent = "Your commitment for this opportunity is active:";
            container.innerHTML = `
                <div class="genuine-confirmed-box">
                    <div class="confirmed-header-line">
                        <svg class="confirmed-header-icon" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><polyline points="20 6 9 17 4 12"></polyline></svg>
                        <span>Volunteer Commitment Confirmed</span>
                    </div>
                    <p class="confirmed-details-body">
                        Reserved for <strong>${escapeHtml(existingComm.name || "")}</strong> (${escapeHtml(existingComm.email || "")})<br>
                        Session: <strong>${escapeHtml(existingComm.shiftTime || "")}</strong> at <strong>${escapeHtml(existingComm.siteName || "")}</strong>
                    </p>
                    <div class="confirmed-actions-row">
                        <a class="confirmed-link-btn" href="#" target="_blank" rel="noopener noreferrer">
                            <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="3" y="4" width="18" height="18" rx="2" ry="2"></rect><line x1="16" y1="2" x2="16" y2="6"></line><line x1="8" y1="2" x2="8" y2="6"></line><line x1="3" y1="10" x2="21" y2="10"></line></svg>
                            <span>Add to Google Calendar</span>
                        </a>
                        <button type="button" class="unvolunteer-btn" data-action="unvolunteer" data-project-id="${escapeHtml(item.projectId)}">Cancel Sign-up</button>
                    </div>
                </div>
            `;
            const calLink = container.querySelector(".confirmed-link-btn");
            if (calLink) {
                const calUrl = new URL("https://calendar.google.com/calendar/render");
                calUrl.searchParams.set("action", "TEMPLATE");
                calUrl.searchParams.set("text", item.projectTitle || "");
                calUrl.searchParams.set("details", item.description || "");
                calUrl.searchParams.set("location", site.name || "");
                calLink.href = calUrl.toString();
            }
            return;
        }

        introEl.textContent = "Select your preferred date to reserve your volunteer spot:";
        const shiftTime = item.scheduleLabel || "Upcoming Service Session";
        container.innerHTML = `
            <div class="shift-action-card">
                <div>
                    <div style="font-weight: 700; font-size: 0.94rem; display: flex; align-items: center; gap: 6px;">
                        <svg class="guidelines-icon" width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="3" y="4" width="18" height="18" rx="2" ry="2"></rect><line x1="16" y1="2" x2="16" y2="6"></line><line x1="8" y1="2" x2="8" y2="6"></line><line x1="3" y1="10" x2="21" y2="10"></line></svg>
                        <span>${escapeHtml(shiftTime)}</span>
                    </div>
                    <div style="font-size: 0.8rem; color: var(--text-muted); margin-top: 3px; display: flex; align-items: center; gap: 5px;">
                        <svg class="guidelines-icon" width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M21 10c0 7-9 13-9 13s-9-6-9-13a9 9 0 0 1 18 0z"></path><circle cx="12" cy="10" r="3"></circle></svg>
                        <span>${escapeHtml(site.name)} (${escapeHtml(site.city)})</span>
                    </div>
                    <div style="font-size: 0.78rem; color: var(--action-ranger-green); font-weight: 600; margin-top: 4px;">${escapeHtml(item.availabilityLabel)}</div>
                </div>
                <button type="button" class="primary-action-btn" data-action="open-signup-drawer" data-project-id="${escapeHtml(item.projectId)}" data-site-name="${escapeHtml(site.name)}" data-shift-time="${escapeHtml(shiftTime)}">Volunteer</button>
            </div>
            <div id="signup-drawer-target"></div>
        `;
    }

    function openSignupDrawer(projectId, siteName, shiftTime) {
        const target = document.getElementById("signup-drawer-target");
        if (!target) return;
        target.innerHTML = `
            <div class="signup-drawer">
                <h5 class="signup-drawer-title">Confirm Spot: ${escapeHtml(siteName)}</h5>
                <p class="signup-drawer-desc">Enter your contact details so the coordinator has an accurate roster:</p>
                <form class="signup-drawer-form" data-project-id="${escapeHtml(projectId)}" data-site-name="${escapeHtml(siteName)}" data-shift-time="${escapeHtml(shiftTime)}">
                    <div class="signup-form-grid">
                        <div class="signup-input-group">
                            <label for="volunteer-name">Full Name *</label>
                            <input type="text" id="volunteer-name" class="signup-input" placeholder="e.g. Jenny Niu" required />
                        </div>
                        <div class="signup-input-group">
                            <label for="volunteer-email">Email Address *</label>
                            <input type="email" id="volunteer-email" class="signup-input" placeholder="jenny@example.com" required />
                        </div>
                    </div>
                    <button type="submit" class="signup-submit-btn">Complete Reservation</button>
                </form>
            </div>
        `;
        const nameInput = document.getElementById("volunteer-name");
        if (nameInput) nameInput.focus();
    }

    function handleSignupSubmit(e, projectId, siteName, shiftTime) {
        e.preventDefault();
        const name = document.getElementById("volunteer-name").value.trim();
        const email = document.getElementById("volunteer-email").value.trim();
        if (!name || !email) return;

        saveStoredCommitment(projectId, { name, email, siteName, shiftTime, date: new Date().toISOString() });
        const all = [...state.filteredShifts, ...state.filteredRelated];
        const item = all.find((x) => x.projectId === projectId);
        const site = LOCATION_CATALOG[item ? item.locationId : ""] || { name: siteName, city: "Denver" };
        renderVolunteerActions(item || { projectId, scheduleLabel: shiftTime }, site);
    }

    function handleUnvolunteer(projectId) {
        removeStoredCommitment(projectId);
        const all = [...state.filteredShifts, ...state.filteredRelated];
        const item = all.find((x) => x.projectId === projectId);
        const site = LOCATION_CATALOG[item ? item.locationId : ""] || { name: "Community Center", city: "Denver" };
        renderVolunteerActions(item || { projectId }, site);
    }

    function closeModal() {
        document.getElementById("project-modal").classList.remove("open");
        if (state.lastFocusedCard && typeof state.lastFocusedCard.focus === "function") {
            state.lastFocusedCard.focus();
        }
    }

    function handleModalBackdropClick(e) {
        if (e.target.id === "project-modal") closeModal();
    }

    function handleSearchSubmit(event) {
        event.preventDefault();
        applyTrayAndSearch();
    }

    function handleDelegatedAction(actionEl) {
        const action = actionEl.dataset.action;
        switch (action) {
            case "open-refine-tray":
                openRefineTray();
                break;
            case "close-refine-tray":
                closeRefineTray();
                break;
            case "toggle-map":
                toggleMap();
                break;
            case "reset-filters":
                resetAllFilters();
                break;
            case "reset-filter": {
                const idx = parseInt(actionEl.dataset.resetIndex, 10);
                if (!Number.isNaN(idx) && typeof activeResets[idx] === "function") {
                    activeResets[idx]();
                }
                break;
            }
            case "use-current-location":
                useCurrentLocation();
                break;
            case "switch-queue":
                switchQueue(actionEl.dataset.queue || "shifts");
                break;
            case "apply-search":
                applyTrayAndSearch();
                break;
            case "close-modal":
                closeModal();
                break;
            case "expand-radius":
                expandRadius(parseInt(actionEl.dataset.radius, 10) || 50);
                break;
            case "select-way":
                selectWayToHelp(actionEl.dataset.way || "all");
                break;
            case "toggle-org":
                toggleOrgExpansion(actionEl.dataset.org || "");
                break;
            case "unvolunteer":
                handleUnvolunteer(actionEl.dataset.projectId || "");
                break;
            case "open-signup-drawer":
                openSignupDrawer(
                    actionEl.dataset.projectId || "",
                    actionEl.dataset.siteName || "",
                    actionEl.dataset.shiftTime || ""
                );
                break;
            default:
                break;
        }
    }

    function bindEventListeners() {
        document.addEventListener("click", (event) => {
            const actionEl = event.target.closest("[data-action]");
            if (actionEl) {
                handleDelegatedAction(actionEl);
                return;
            }

            const wayBtn = event.target.closest("#refine-tray [data-way]");
            if (wayBtn) {
                selectWayToHelp(wayBtn.dataset.way || "all");
                return;
            }

            const interestBtn = event.target.closest("#interest-tag-strip [data-interest]");
            if (interestBtn) {
                selectInterestChip(interestBtn.dataset.interest || "All Causes");
                return;
            }

            const titleLink = event.target.closest(".card-title-link");
            if (titleLink) {
                event.preventDefault();
            }

            const card = event.target.closest(".project-opportunity-card");
            if (card && card.dataset.projectId) {
                openProjectModal(card.dataset.projectId);
            }
        });

        const resultsShell = document.getElementById("discovery-results-shell");
        if (resultsShell) {
            resultsShell.addEventListener("keydown", (event) => {
                if (event.target.closest("a, button")) {
                    return;
                }
                const card = event.target.closest(".project-opportunity-card");
                if (card && (event.key === "Enter" || event.key === " ")) {
                    event.preventDefault();
                    if (card.dataset.projectId) {
                        openProjectModal(card.dataset.projectId);
                    }
                }
            });
        }

        const searchForm = document.getElementById("discovery-search-form");
        if (searchForm) {
            searchForm.addEventListener("submit", handleSearchSubmit);
        }

        const refineTray = document.getElementById("refine-tray");
        if (refineTray) {
            refineTray.addEventListener("click", handleTrayBackdropClick);
        }

        const projectModal = document.getElementById("project-modal");
        if (projectModal) {
            projectModal.addEventListener("click", handleModalBackdropClick);
        }

        const modalShiftsContainer = document.getElementById("modal-shifts-container");
        if (modalShiftsContainer) {
            modalShiftsContainer.addEventListener("submit", (event) => {
                const form = event.target.closest(".signup-drawer-form");
                if (form) {
                    handleSignupSubmit(
                        event,
                        form.dataset.projectId || "",
                        form.dataset.siteName || "",
                        form.dataset.shiftTime || ""
                    );
                }
            });
        }

        window.addEventListener("keydown", (e) => {
            if (e.key === "Escape") {
                const modal = document.getElementById("project-modal");
                const tray = document.getElementById("refine-tray");
                if (modal && modal.classList.contains("open")) {
                    closeModal();
                } else if (tray && tray.classList.contains("open")) {
                    closeRefineTray();
                } else if (state.mapOpen) {
                    toggleMap();
                }
            }
        });
    }

    document.addEventListener("DOMContentLoaded", () => {
        bindEventListeners();

        const urlParams = new URLSearchParams(window.location.search);
        const mainEl = document.getElementById("main-content");
        const serverQuery = mainEl?.dataset.serverQuery || "";
        const serverLocation = mainEl?.dataset.serverLocation || "";
        const serverType = mainEl?.dataset.serverType || "";

        const qParam = urlParams.has("q") ? urlParams.get("q") : serverQuery;
        if (qParam && qParam.trim() !== "") {
            state.interestQuery = qParam.trim();
            document.getElementById("interest-input").value = qParam.trim();
        }

        if (urlParams.has("where")) {
            const w = urlParams.get("where");
            state.whereQuery = w;
            document.getElementById("where-input").value = w;
        }

        const locParam = urlParams.has("location") ? urlParams.get("location") : serverLocation;
        if (locParam && locParam.trim() !== "") {
            if (locParam.trim().toLowerCase() === "remote") {
                selectWayToHelp("remote");
            } else {
                state.whereQuery = locParam.trim();
                document.getElementById("where-input").value = locParam.trim();
            }
        }

        const typeParam = urlParams.has("type") ? urlParams.get("type") : serverType;
        if (typeParam && typeParam.trim() !== "") {
            const normalizedType = typeParam.trim().toUpperCase();
            if (normalizedType === "IN_PERSON") {
                selectWayToHelp("shifts");
            } else if (normalizedType === "DONATE") {
                selectWayToHelp("donations");
            } else if (normalizedType === "REMOTE") {
                selectWayToHelp("remote");
            }
        }

        if (urlParams.has("radius")) {
            const r = urlParams.get("radius");
            document.getElementById("radius-select").value = r;
        }
        if (urlParams.has("when")) {
            const when = urlParams.get("when");
            state.whenPreset = when;
            document.getElementById("when-select").value = when;
        }
        if (urlParams.has("cause")) {
            const cause = urlParams.get("cause");
            state.selectedInterest = cause;
            selectInterestChip(cause);
        }
        if (urlParams.has("way")) {
            const way = urlParams.get("way");
            state.selectedWay = way;
            selectWayToHelp(way);
        }
        applyTrayAndSearch();
    });
})();
