package com.jss.bitchat.data.local.db

import androidx.room.Database
import androidx.room.RoomDatabase
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Database(
    entities = [
        PeerEntity::class,
        ConversationEntity::class,
        MessageEntity::class,
        AnnouncementEntity::class,
        SharedNoteEntity::class,
        FileTransferEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class BitChatDatabase : RoomDatabase() {
    abstract fun bitChatDao(): BitChatDao
}

/**
 * Seeds the on-device Room database on first launch with the initial campus
 * dataset matching `database/seed.sql` so all screens are immediately rich and
 * usable offline, while dynamically merging real discovered BLE peers.
 */
object BitChatSeedData {
    private val json = Json { encodeDefaults = true }

    suspend fun seedIfEmpty(dao: BitChatDao, localPeerHexId: String) {
        if (dao.countUsers() > 0) return

        val now = System.currentTimeMillis()
        val minute = 60_000L
        val hour = 60 * minute
        val day = 24 * hour

        dao.insertPeers(
            listOf(
                PeerEntity(
                    id = "me",
                    peerHexId = localPeerHexId,
                    fullName = "Arjun Mehta",
                    initials = "AM",
                    avatarColor = "avatar-me",
                    roleLabel = "Computer Science · Year 2",
                    campus = "JSS Campus",
                    statusLabel = "Active now",
                    isSelf = true,
                    isNearby = true,
                    isBleConnected = false,
                    signalBars = 5,
                    lastSeenAt = now
                ),
                PeerEntity(
                    id = "maya",
                    peerHexId = "a1b2c3d4e5f60002a1b2c3d4e5f60002",
                    fullName = "Maya Iyer",
                    initials = "MI",
                    avatarColor = "avatar-maya",
                    roleLabel = "Computer Science · Year 2",
                    campus = "JSS Campus",
                    statusLabel = "Active now",
                    isSelf = false,
                    isNearby = true,
                    signalBars = 5,
                    lastSeenAt = now - 2 * minute
                ),
                PeerEntity(
                    id = "rohan",
                    peerHexId = "a1b2c3d4e5f60003a1b2c3d4e5f60003",
                    fullName = "Rohan Das",
                    initials = "RD",
                    avatarColor = "avatar-rohan",
                    roleLabel = "Computer Science · Year 2",
                    campus = "JSS Campus",
                    statusLabel = "Active now",
                    isSelf = false,
                    isNearby = true,
                    signalBars = 4,
                    lastSeenAt = now - 18 * minute
                ),
                PeerEntity(
                    id = "prof",
                    peerHexId = "a1b2c3d4e5f60004a1b2c3d4e5f60004",
                    fullName = "Prof. Sen",
                    initials = "PS",
                    avatarColor = "avatar-prof",
                    roleLabel = "Faculty · Computer Science",
                    campus = "JSS Campus",
                    statusLabel = "Last seen 1h ago",
                    isSelf = false,
                    isNearby = true,
                    signalBars = 3,
                    lastSeenAt = now - hour
                ),
                PeerEntity(
                    id = "anika",
                    peerHexId = "a1b2c3d4e5f60005a1b2c3d4e5f60005",
                    fullName = "Anika Roy",
                    initials = "AR",
                    avatarColor = "avatar-anika",
                    roleLabel = "Biology · Year 3",
                    campus = "JSS Campus",
                    statusLabel = "Active now",
                    isSelf = false,
                    isNearby = true,
                    signalBars = 4,
                    lastSeenAt = now - 3 * hour
                )
            )
        )

        dao.insertConversations(
            listOf(
                ConversationEntity(
                    id = "maya",
                    peerHexId = "a1b2c3d4e5f60002a1b2c3d4e5f60002",
                    title = "Maya Iyer",
                    initials = "MI",
                    avatarColor = "avatar-maya",
                    roleLabel = "Computer Science · Year 2",
                    statusLabel = "Active now",
                    isGroup = false,
                    memberCount = 2,
                    unread = true,
                    lastMessagePreview = "I found a shortcut through the library!",
                    displayTime = "2m",
                    relaySummary = "Messages travel via Maya Iyer · 1 relay hop",
                    relayHopsJson = json.encodeToString(
                        listOf(
                            RelayHopItem("You", "AM", isRelay = false),
                            RelayHopItem("Maya Iyer", "MI", isRelay = true)
                        )
                    ),
                    lastActivityAt = now - 2 * minute
                ),
                ConversationEntity(
                    id = "rohan",
                    peerHexId = "a1b2c3d4e5f60003a1b2c3d4e5f60003",
                    title = "Rohan Das",
                    initials = "RD",
                    avatarColor = "avatar-rohan",
                    roleLabel = "Computer Science · Year 2",
                    statusLabel = "Active now",
                    isGroup = false,
                    memberCount = 2,
                    unread = true,
                    lastMessagePreview = "Sending you the lecture notes in a sec",
                    displayTime = "18m",
                    relaySummary = "Messages travel via Maya Iyer · 1 relay hop",
                    relayHopsJson = json.encodeToString(
                        listOf(
                            RelayHopItem("You", "AM", isRelay = false),
                            RelayHopItem("Maya Iyer", "MI", isRelay = true),
                            RelayHopItem("Rohan Das", "RD", isRelay = false)
                        )
                    ),
                    lastActivityAt = now - 18 * minute
                ),
                ConversationEntity(
                    id = "prof",
                    peerHexId = "a1b2c3d4e5f60004a1b2c3d4e5f60004",
                    title = "Prof. Sen",
                    initials = "PS",
                    avatarColor = "avatar-prof",
                    roleLabel = "Faculty · Computer Science",
                    statusLabel = "Last seen 1h ago",
                    isGroup = false,
                    memberCount = 2,
                    unread = false,
                    lastMessagePreview = "Don't forget, lab starts at 2 pm",
                    displayTime = "1h",
                    relaySummary = "Direct campus link · 0 relay hops",
                    relayHopsJson = json.encodeToString(
                        listOf(
                            RelayHopItem("You", "AM", isRelay = false),
                            RelayHopItem("Prof. Sen", "PS", isRelay = false)
                        )
                    ),
                    lastActivityAt = now - hour
                ),
                ConversationEntity(
                    id = "anika",
                    peerHexId = "a1b2c3d4e5f60005a1b2c3d4e5f60005",
                    title = "Anika Roy",
                    initials = "AR",
                    avatarColor = "avatar-anika",
                    roleLabel = "Biology · Year 3",
                    statusLabel = "Active now",
                    isGroup = false,
                    memberCount = 2,
                    unread = false,
                    lastMessagePreview = "That would be super helpful, thanks!",
                    displayTime = "3h",
                    relaySummary = "Messages travel via Maya Iyer · 1 relay hop",
                    relayHopsJson = json.encodeToString(
                        listOf(
                            RelayHopItem("You", "AM", isRelay = false),
                            RelayHopItem("Maya Iyer", "MI", isRelay = true),
                            RelayHopItem("Anika Roy", "AR", isRelay = false)
                        )
                    ),
                    lastActivityAt = now - 3 * hour
                ),
                ConversationEntity(
                    id = "study",
                    peerHexId = null,
                    title = "CS Study Group",
                    initials = "CS",
                    avatarColor = "avatar-study",
                    roleLabel = "Group · Campus Mesh Broadcast",
                    statusLabel = "Broadcast channel",
                    isGroup = true,
                    memberCount = 8,
                    unread = false,
                    lastMessagePreview = "Rohan: shared the revision sheet",
                    displayTime = "Yesterday",
                    relaySummary = "Group mesh broadcast · multi-hop",
                    relayHopsJson = json.encodeToString(
                        listOf(
                            RelayHopItem("You", "AM", isRelay = false),
                            RelayHopItem("Nearby Relays", "ML", isRelay = true),
                            RelayHopItem("CS Study Group", "CS", isRelay = false)
                        )
                    ),
                    lastActivityAt = now - day
                )
            )
        )

        dao.insertMessages(
            listOf(
                MessageEntity(conversationId = "maya", entryType = "day_divider", dayLabel = "TODAY, 10:14 AM", createdAt = now - 30 * minute),
                MessageEntity(conversationId = "maya", senderId = "maya", senderName = "Maya Iyer", body = "Hey! Are you heading to the library after class?", deliveryStatus = "read", displayTime = "10:14 AM", createdAt = now - 29 * minute),
                MessageEntity(conversationId = "maya", senderId = "me", senderName = "Arjun Mehta", body = "Yeah, probably around 12. Want me to save you a spot?", deliveryStatus = "read", displayTime = "10:16 AM", createdAt = now - 27 * minute),
                MessageEntity(conversationId = "maya", senderId = "maya", senderName = "Maya Iyer", body = "That'd be amazing! The Wi-Fi's been down again on the second floor.", deliveryStatus = "read", displayTime = "10:17 AM", createdAt = now - 26 * minute),
                MessageEntity(conversationId = "maya", entryType = "relay_notice", relayLabel = "Message relayed via Maya Iyer", createdAt = now - 25 * minute),
                MessageEntity(conversationId = "maya", senderId = "maya", senderName = "Maya Iyer", body = "I found a shortcut through the library! Come in from the east entrance, it's much quieter.", deliveryStatus = "read", displayTime = "10:19 AM", createdAt = now - 24 * minute),
                MessageEntity(conversationId = "maya", senderId = "me", senderName = "Arjun Mehta", hasAttachment = true, attachmentName = "Lecture 04 — Networks.pdf", attachmentBadge = "PDF", attachmentSizeLabel = "2.4 MB · Tap to open", deliveryStatus = "read", displayTime = "10:21 AM", createdAt = now - 22 * minute),

                MessageEntity(conversationId = "rohan", entryType = "day_divider", dayLabel = "TODAY, 9:42 AM", createdAt = now - 50 * minute),
                MessageEntity(conversationId = "rohan", senderId = "rohan", senderName = "Rohan Das", body = "Hey Arjun, did you get the notes from yesterday's lecture?", deliveryStatus = "read", displayTime = "9:42 AM", createdAt = now - 49 * minute),
                MessageEntity(conversationId = "rohan", senderId = "me", senderName = "Arjun Mehta", body = "Not yet, the network's been patchy in my block.", deliveryStatus = "read", displayTime = "9:45 AM", createdAt = now - 46 * minute),
                MessageEntity(conversationId = "rohan", entryType = "relay_notice", relayLabel = "Message relayed via Maya Iyer", createdAt = now - 45 * minute),
                MessageEntity(conversationId = "rohan", senderId = "rohan", senderName = "Rohan Das", body = "Sending you the lecture notes in a sec. They'll hop over via Maya.", deliveryStatus = "delivered", displayTime = "9:47 AM", createdAt = now - 44 * minute),

                MessageEntity(conversationId = "prof", entryType = "day_divider", dayLabel = "TODAY, 8:32 AM", createdAt = now - 90 * minute),
                MessageEntity(conversationId = "prof", senderId = "prof", senderName = "Prof. Sen", body = "Good morning, everyone. Don't forget, lab starts at 2 pm in the computer lab.", deliveryStatus = "read", displayTime = "8:32 AM", createdAt = now - 89 * minute),
                MessageEntity(conversationId = "prof", senderId = "me", senderName = "Arjun Mehta", body = "Thanks, Professor. See you there!", deliveryStatus = "read", displayTime = "8:36 AM", createdAt = now - 85 * minute),

                MessageEntity(conversationId = "anika", entryType = "day_divider", dayLabel = "YESTERDAY, 3:10 PM", createdAt = now - day - 3 * hour),
                MessageEntity(conversationId = "anika", senderId = "me", senderName = "Arjun Mehta", body = "I can share my notes from the biology seminar if you need them.", deliveryStatus = "read", displayTime = "3:10 PM", createdAt = now - day - 2 * hour),
                MessageEntity(conversationId = "anika", senderId = "anika", senderName = "Anika Roy", body = "That would be super helpful, thanks!", deliveryStatus = "read", displayTime = "3:14 PM", createdAt = now - day - hour),

                MessageEntity(conversationId = "study", entryType = "day_divider", dayLabel = "YESTERDAY, 4:18 PM", createdAt = now - day - 2 * hour),
                MessageEntity(conversationId = "study", senderId = "rohan", senderName = "Rohan Das", body = "Just shared the revision sheet in notes. Let me know if you can open it.", deliveryStatus = "read", displayTime = "4:18 PM", createdAt = now - day - hour),
                MessageEntity(conversationId = "study", senderId = "maya", senderName = "Maya Iyer", body = "Got it! Downloaded for offline.", deliveryStatus = "read", displayTime = "4:22 PM", createdAt = now - day)
            )
        )

        dao.insertAnnouncements(
            listOf(
                AnnouncementEntity(
                    remoteId = "seed-ann-1",
                    tag = "Campus update",
                    title = "Power restoration in the north block",
                    body = "The electricity board has confirmed that power will be restored by 3:30 pm today. The library and student centre are open as usual. Please charge your devices at the student centre if needed.",
                    authorId = "student-affairs",
                    authorName = "Student Affairs",
                    authorInitials = "SA",
                    authorColor = "avatar-prof",
                    featured = true,
                    displayDate = "Today · 9:20 am",
                    createdAt = now - hour
                ),
                AnnouncementEntity(
                    remoteId = "seed-ann-2",
                    tag = "Academic",
                    title = "CS lab moved to Room 204",
                    body = "Today's networks lab will meet in the second-floor lab instead. Same time, 2 pm.",
                    authorId = "prof",
                    authorName = "Prof. Sen",
                    authorInitials = "PS",
                    authorColor = "avatar-prof",
                    featured = false,
                    displayDate = "Today · 8:32 am",
                    createdAt = now - 2 * hour
                ),
                AnnouncementEntity(
                    remoteId = "seed-ann-3",
                    tag = "Community",
                    title = "Book exchange this Friday",
                    body = "Bring books you no longer need to the courtyard between 12 and 2. Everyone welcome!",
                    authorId = "maya",
                    authorName = "Maya Iyer",
                    authorInitials = "MI",
                    authorColor = "avatar-maya",
                    featured = false,
                    displayDate = "Yesterday · 4:15 pm",
                    createdAt = now - day
                )
            )
        )

        dao.insertNotes(
            listOf(
                SharedNoteEntity(
                    remoteId = "seed-note-1",
                    category = "Computer Science",
                    title = "Computer Networks — Unit 4",
                    description = "Routing algorithms, distance vector and link state protocols, subnetting examples, and key exam questions.",
                    noteType = "Lecture notes",
                    authorId = "rohan",
                    authorName = "Rohan Das",
                    authorInitials = "RD",
                    authorColor = "avatar-rohan",
                    fileName = "Networks_Unit_4.pdf",
                    mimeType = "application/pdf",
                    sizeBytes = 2516582L,
                    sizeLabel = "2.4 MB",
                    availableOffline = true,
                    displayDate = "Today",
                    createdAt = now - 2 * hour
                ),
                SharedNoteEntity(
                    remoteId = "seed-note-2",
                    category = "Computer Science",
                    title = "Data Structures — Quick revision",
                    description = "A concise guide to trees, graph traversal, sorting complexity, and common interview problems.",
                    noteType = "Study guide",
                    authorId = "maya",
                    authorName = "Maya Iyer",
                    authorInitials = "MI",
                    authorColor = "avatar-maya",
                    fileName = "Data_Structures_Rev.pdf",
                    mimeType = "application/pdf",
                    sizeBytes = 1153434L,
                    sizeLabel = "1.1 MB",
                    availableOffline = true,
                    displayDate = "Yesterday",
                    createdAt = now - day
                ),
                SharedNoteEntity(
                    remoteId = "seed-note-3",
                    category = "Biology",
                    title = "Cell Biology — Lecture 08",
                    description = "Annotated diagrams and lecture summary covering membrane transport and cell signalling.",
                    noteType = "Lecture notes",
                    authorId = "anika",
                    authorName = "Anika Roy",
                    authorInitials = "AR",
                    authorColor = "avatar-anika",
                    fileName = "Cell_Biology_Lec08.pdf",
                    mimeType = "application/pdf",
                    sizeBytes = 3984589L,
                    sizeLabel = "3.8 MB",
                    availableOffline = true,
                    displayDate = "Yesterday",
                    createdAt = now - day - 2 * hour
                ),
                SharedNoteEntity(
                    remoteId = "seed-note-4",
                    category = "Computer Science",
                    title = "Networks Lab — Practice sheet",
                    description = "Practice exercises for configuring a local network, IP addressing, and packet analysis.",
                    noteType = "Practice sheet",
                    authorId = "prof",
                    authorName = "Prof. Sen",
                    authorInitials = "PS",
                    authorColor = "avatar-prof",
                    fileName = "Networks_Lab_Practice.pdf",
                    mimeType = "application/pdf",
                    sizeBytes = 798720L,
                    sizeLabel = "780 KB",
                    availableOffline = true,
                    displayDate = "Mon",
                    createdAt = now - 3 * day
                ),
                SharedNoteEntity(
                    remoteId = "seed-note-5",
                    category = "Mathematics",
                    title = "Linear Algebra — Formula sheet",
                    description = "Eigenvalues, matrix decompositions, and the most-used formulas from this semester.",
                    noteType = "Reference",
                    authorId = "rohan",
                    authorName = "Rohan Das",
                    authorInitials = "RD",
                    authorColor = "avatar-rohan",
                    fileName = "Linear_Algebra_Formulas.pdf",
                    mimeType = "application/pdf",
                    sizeBytes = 942080L,
                    sizeLabel = "920 KB",
                    availableOffline = true,
                    displayDate = "Mon",
                    createdAt = now - 3 * day - 2 * hour
                ),
                SharedNoteEntity(
                    remoteId = "seed-note-6",
                    category = "Biology",
                    title = "Seminar — Field research notes",
                    description = "Shared observations, references, and a summary from last week's campus field study.",
                    noteType = "Study guide",
                    authorId = "anika",
                    authorName = "Anika Roy",
                    authorInitials = "AR",
                    authorColor = "avatar-anika",
                    fileName = "Field_Research_Notes.pdf",
                    mimeType = "application/pdf",
                    sizeBytes = 1677722L,
                    sizeLabel = "1.6 MB",
                    availableOffline = true,
                    displayDate = "Fri",
                    createdAt = now - 5 * day
                )
            )
        )

        dao.insertTransfers(
            listOf(
                FileTransferEntity(
                    id = "incoming-maya",
                    direction = "incoming",
                    peerId = "maya",
                    peerHexId = "a1b2c3d4e5f60002a1b2c3d4e5f60002",
                    peerName = "Maya Iyer",
                    peerInitials = "MI",
                    peerColor = "avatar-maya",
                    filesJson = json.encodeToString(
                        listOf(TransferFileItem("Campus_photos.zip", 13421773L, "application/zip"))
                    ),
                    status = "waiting",
                    progress = 0,
                    displayTime = "Just now",
                    createdAt = now
                ),
                FileTransferEntity(
                    id = "received-rohan",
                    direction = "incoming",
                    peerId = "rohan",
                    peerHexId = "a1b2c3d4e5f60003a1b2c3d4e5f60003",
                    peerName = "Rohan Das",
                    peerInitials = "RD",
                    peerColor = "avatar-rohan",
                    filesJson = json.encodeToString(
                        listOf(TransferFileItem("Networks_Unit_4.pdf", 2516582L, "application/pdf"))
                    ),
                    status = "received",
                    progress = 100,
                    displayTime = "Yesterday",
                    createdAt = now - day
                ),
                FileTransferEntity(
                    id = "sent-maya",
                    direction = "outgoing",
                    peerId = "maya",
                    peerHexId = "a1b2c3d4e5f60002a1b2c3d4e5f60002",
                    peerName = "Maya Iyer",
                    peerInitials = "MI",
                    peerColor = "avatar-maya",
                    filesJson = json.encodeToString(
                        listOf(TransferFileItem("Lab_diagram.png", 1677722L, "image/png"))
                    ),
                    status = "sent",
                    progress = 100,
                    displayTime = "Yesterday",
                    createdAt = now - day - hour
                )
            )
        )
    }
}
