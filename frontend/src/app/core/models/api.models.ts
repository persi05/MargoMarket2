export interface LookupResponse {
  id: number;
  name: string;
}

export interface DictionariesResponse {
  servers: LookupResponse[];
  itemTypes: LookupResponse[];
  rarities: LookupResponse[];
  currencies: LookupResponse[];
}

export interface ItemResponse {
  id: number;
  externalId: number;
  name: string;
  iconUrl: string;
  level: number;
  itemType: LookupResponse;
  rarity: LookupResponse;
  description: string | null;
  stats: string | null;
}

export interface UserResponse {
  id: number;
  username: string;
  displayName: string;
  email: string;
  role: string;
  createdAt: string;
}

export interface LoginRequest {
  username: string;
  password: string;
}

export interface RegisterRequest {
  username: string;
  displayName: string;
  email: string;
  password: string;
}

export interface LoginResponse {
  tokenType: string;
  accessToken: string;
  expiresIn: number;
  user: UserResponse;
}

export interface AuctionSummary {
  currency: 'PLN' | 'GOLD';
  startingAmount: number | null;
  highestAmount: number | null;
  bidCount: number;
  endsAt: string;
  status: string;
}

interface ListingCommon {
  auction?: AuctionSummary | null;
  saleMode?: 'FIXED' | 'AUCTION';
  id: number;
  itemId: number | null;
  itemName: string;
  iconUrl: string | null;
  itemDescription: string | null;
  itemStats: string | null;
  itemType: LookupResponse | null;
  level: number | null;
  enhancementLevel: number;
  bound: boolean;
  rarity: LookupResponse | null;
  price: number | null;
  currency: LookupResponse;
  server: LookupResponse;
  contact: string | null;
  status: string;
  listingKind: 'ITEM' | 'GOLD';
  goldAmount: number | null;
  priceMinor: number | null;
  goldRateMode: 'M_PER_PLN' | 'PLN_PER_G' | 'PACKAGE' | null;
  rateGoldUnits: number | null;
  ratePriceMinor: number | null;
  description: string | null;
  sellerId: number;
  sellerDisplayName: string;
  createdAt: string;
  soldAt: string | null;
}

export interface ItemListingResponse extends ListingCommon {
  listingKind: 'ITEM';
  itemType: LookupResponse;
  rarity: LookupResponse;
  level: number;
  goldAmount: null;
  priceMinor: null;
}

export interface GoldListingResponse extends ListingCommon {
  listingKind: 'GOLD';
  itemType: null;
  rarity: null;
  level: null;
  price: null;
  goldAmount: number;
}

export type ListingResponse = ItemListingResponse | GoldListingResponse;

export interface ListingCommentResponse {
  id: number;
  authorId: number;
  authorDisplayName: string;
  seller: boolean;
  body: string;
  createdAt: string;
  canDelete: boolean;
}

export interface ConversationResponse {
  id: number;
  listingId: number | null;
  itemName: string;
  buyerId: number;
  buyerDisplayName: string;
  sellerId: number;
  sellerDisplayName: string;
  intermediaryId: number | null;
  intermediaryDisplayName: string | null;
  intermediaryStatus: 'NONE' | 'REQUESTED' | 'ASSIGNED';
  updatedAt: string;
  lastMessage: string;
  unreadCount: number;
  closedAt: string | null;
  contactRequestStatus: 'NONE' | 'PENDING' | 'ACCEPTED' | 'REJECTED';
  contactRequesterId: number | null;
  contactRequestAllowed: boolean;
}

export type ConversationReportReason = 'SCAM' | 'FRAUD';

export interface ConversationReportResponse {
  id: number;
  conversationId: number;
  itemName: string;
  buyerDisplayName: string;
  sellerDisplayName: string;
  reporterDisplayName: string;
  reportedUserDisplayName: string;
  reason: ConversationReportReason;
  details: string | null;
  status: 'OPEN' | 'REVIEWED';
  createdAt: string;
  reviewedAt: string | null;
}

export interface ChatMessageResponse {
  id: number;
  senderId: number | null;
  senderDisplayName: string | null;
  senderRole: 'buyer' | 'seller' | 'intermediary' | 'system';
  kind: 'TEXT' | 'SYSTEM';
  body: string;
  createdAt: string;
}

export interface ListingRequest {
  itemId: number;
  itemName: string;
  itemTypeId: number;
  level: number;
  enhancementLevel: number;
  bound: boolean;
  rarityId: number;
  price: number;
  currencyId: number;
  serverId: number;
  contact: string;
}

export interface ListingFilter {
  search?: string;
  serverId?: number | string;
  itemTypeId?: number | string;
  rarityId?: number | string;
  bound?: boolean | string;
  currencyId?: number | string;
  minLevel?: number | string;
  maxLevel?: number | string;
  status?: string;
  page?: number;
}

export interface PageResponse<T> {
  content: T[];
  page: number;
  size: number;
  totalElements: number;
  totalPages: number;
  first: boolean;
  last: boolean;
}

export interface ApiError {
  status: number;
  message: string;
  errors?: Record<string, string>;
  timestamp?: string;
}

export interface UserStats {
  totalListings: number;
  activeListings: number;
  soldListings: number;
}

export interface AdminUserRowResponse {
  user: UserResponse;
  stats: UserStats;
}

export interface NotificationResponse {
  auctionId?: number | null;
  id: number;
  type: string;
  message: string;
  read: boolean;
  createdAt: string;
}

export interface UnreadNotificationsResponse {
  count: number;
}

export interface BlockedWord {
  id: number;
  term: string;
  matchMode: 'EXACT' | 'PREFIX';
  enabled: boolean;
}

export type BlockedWordRequest = Omit<BlockedWord, 'id'>;

export interface CommentPostingStatus {
  retryAfterSeconds: number;
  muteRemainingSeconds: number;
  serverTime: string;
  mutedUntil: string | null;
}

export interface CommentSendResponse {
  comment: ListingCommentResponse;
  censored: boolean;
  postingStatus: CommentPostingStatus;
}

export type WorldType = 'TRANSFERABLE' | 'ISOLATED' | 'PRIVATE';

export interface WorldRates {
  id: number;
  name: string;
  worldType: WorldType;
  goldPerPln: number | null;
  upgradeMillionPriceGrosze: number | null;
  essencePriceGrosze: number | null;
  ratesUpdatedAt: string | null;
}

export type WorldRatesRequest = Omit<WorldRates, 'id' | 'name' | 'ratesUpdatedAt'> & { name?: string };

export interface PriceLevel {
  enhancement: number;
  basis: 'DIRECT' | 'ESTIMATED' | 'NONE';
  baseGrosze: number | null;
  upgradeGrosze: number | null;
  totalGrosze: number | null;
  totalGold: number | null;
  sampleCount: number;
  lowData: boolean;
  upgradeRateMissing: boolean;
  /** Samples from the other bound state, moved over with the unbinding cost. */
  convertedSamples: number;
}

export interface PriceOverview {
  itemId: number;
  itemName: string;
  rarity: string;
  level: number;
  serverId: number;
  serverName: string;
  worldType: WorldType;
  goldPerPln: number | null;
  /** False for skrytki, torby, talizmany and other items without +1…+5; levels then hold only +0. */
  upgradeable: boolean;
  bindable: boolean;
  /** Dragon scales needed to unbind the item; null when it cannot be bound or the rarity has no known cost. */
  unbindScales: number | null;
  /** Unbinding cost in grosze at the fixed 80 SŁ per 1 zł. */
  unbindGrosze: number | null;
  recentOnly: boolean;
  recentDays: number;
  marketWorlds: string[];
  levels: PriceLevel[];
}

export interface PriceHistoryEntry {
  listingId: number;
  source: 'SALE' | 'AUCTION' | 'OFFER';
  serverName: string;
  enhancement: number;
  bound: boolean;
  currency: 'PLN' | 'GOLD';
  amount: number;
  plnGrosze: number | null;
  at: string;
}

/** Confirmed exchange the current user bought in and has not reviewed yet. */
export interface PendingReview {
  confirmationId: number;
  /** Conversation in which the intermediary confirmed the exchange. */
  conversationId: number | null;
  sellerId: number;
  sellerDisplayName: string;
  itemName: string;
  confirmedAt: string;
  reviewableUntil: string;
}

export interface SellerReview {
  id: number;
  rating: number;
  comment: string | null;
  buyerId: number;
  buyerDisplayName: string;
  itemName: string;
  createdAt: string;
}

export interface ReviewSummary {
  count: number;
  average: number | null;
  positivePercent: number | null;
  /** distribution[i] = number of reviews rated i + 1. */
  distribution: number[];
}

export interface SellerReviewsResponse {
  summary: ReviewSummary;
  reviews: PageResponse<SellerReview>;
}
