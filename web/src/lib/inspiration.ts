export const inspirationGuides = [
  {
    slug: "your-first-hour",
    category: "Getting started",
    title: "Your first hour can make a difference.",
    summary:
      "You don’t need a perfect plan to begin. Just a little time and a cause you care about.",
    image: "/images/pantry-produce.jpg",
    imageAlt: "Crates filled with fresh produce",
    intro:
      "A first volunteer shift can feel like a big step. Start with something small, specific, and close to home. One hour sorting food or tending a shared space is a real contribution—and a chance to discover what you enjoy.",
    sections: [
      {
        title: "Follow something you care about",
        text: "Think about a need you notice in your own community. Food, outdoor spaces, reading, and companionship are all places to begin. Choose one cause that makes you curious instead of trying to find the perfect project.",
      },
      {
        title: "Choose a commitment you can keep",
        text: "Read the project details before choosing a time. Check the location, age requirements, physical tasks, accessibility information, and anything you need to bring. Leave a little room in your day for getting there and meeting the organizer.",
      },
      {
        title: "Arrive ready to learn",
        text: "You don’t have to know every answer. Introduce yourself, listen to the instructions, and ask questions when a task is unclear. Tell the organizer if you need a different task or an adjustment to participate comfortably.",
      },
      {
        title: "Let one good experience lead to another",
        text: "Afterward, notice what felt meaningful. Was it the work, the people, or the cause? You can return to the same project or try something new. The best next step is one you can look forward to.",
      },
    ],
    action: "Find your first opportunity",
    href: "/projects",
  },
  {
    slug: "service-as-a-family",
    category: "Better together",
    title: "Make service a family tradition.",
    summary:
      "Small, shared moments can help everyone feel a little more connected to their community.",
    image: "/images/food.jpg",
    imageAlt: "Volunteers working together to prepare food donations",
    intro:
      "Serving together gives a family something to do, talk about, and remember. The goal isn’t a perfect day. It’s finding a useful activity that works for the ages, abilities, and attention spans in your family.",
    sections: [
      {
        title: "Choose the project together",
        text: "Ask each person what they would enjoy helping with. Let children suggest causes and help make the choice. Sorting supplies, caring for outdoor spaces, and simple preparation tasks can be good starting points when the organizer welcomes younger volunteers.",
      },
      {
        title: "Check that everyone can take part",
        text: "Read the minimum age, supervision rules, accessibility details, and group limit. A family-friendly task may still need an adult beside each child. Confirm any unclear requirements with the organizer before making plans.",
      },
      {
        title: "Keep the first visit manageable",
        text: "Pick a time that fits your family’s routine and explain what to expect before you arrive. Bring the items listed by the organizer. Let everyone know it’s okay to ask for instructions or a break.",
      },
      {
        title: "Make room for a conversation",
        text: "On the way home, ask what each person noticed or enjoyed. Talk about the people and purpose behind the work without making assumptions about anyone’s circumstances. If the day worked well, choose a realistic time to do it again.",
      },
    ],
    action: "Explore opportunities together",
    href: "/projects?group=2",
  },
  {
    slug: "a-team-day-with-purpose",
    category: "For teams & organizers",
    title: "Give your next team day a little more purpose.",
    summary:
      "Bring your group together around useful work, a clear plan, and a shared reason to show up.",
    image: "/images/service-yardwork.png",
    imageAlt: "A group of neighbors enjoying a day of gardening together",
    intro:
      "A good group service day starts with the community’s needs. Whether you’re planning with coworkers, friends, or a neighborhood group, focus on work that is useful to the organizer and welcoming to the people taking part.",
    sections: [
      {
        title: "Start with the need",
        text: "Choose a cause your group cares about, then look for a project with room for your actual group size. Don’t assume a project can accommodate extra people. Keep the organizer’s requested tasks at the center of your plan.",
      },
      {
        title: "Make participation comfortable",
        text: "Ask about accessibility needs and offer tasks that suit different abilities where the project allows it. Be clear about transport, clothing, equipment, and timing. Avoid making anyone feel pressured to share personal circumstances.",
      },
      {
        title: "Give everyone the same plan",
        text: "Share the exact venue, meeting point, selected time, and preparation details. Multi-location projects may have different times at each site, so double-check that your whole group is heading to the same place.",
      },
      {
        title: "Finish with a useful next step",
        text: "Thank the organizer and your group, and ask what would be helpful next time. A smaller recurring commitment may be more useful than a single large event. If your organization has a need of its own, start shaping a project to invite others to help.",
      },
    ],
    action: "Plan a project for your community",
    href: "/find-volunteers",
  },
] as const;

export function findInspirationGuide(slug: string) {
  return inspirationGuides.find((guide) => guide.slug === slug);
}
