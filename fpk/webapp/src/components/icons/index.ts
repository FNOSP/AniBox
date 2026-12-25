/**
 * AniBox 统一动态图标入口
 *
 * 规则：
 * 1. 优先使用 pqoqubbw/icons (lucide-animated) 原生 motion/react 动态组件（位于 ./pqo/）
 * 2. 对 pqoqubbw/icons 尚未收录的图标，统一通过 withAnimatedIcon 为 lucide-react 原图标包裹弹簧微动效，绝不手编 SVG 路径
 * 3. 全项目禁止直接从 "lucide-react" 导入静态图标，禁止使用 Emoji 充当 UI 图标
 */
import {
  Bug as RawBug,
  Building2 as RawBuilding2,
  CalendarPlus as RawCalendarPlus,
  Camera as RawCamera,
  Captions as RawCaptions,
  CircleMinus as RawCircleMinus,
  Clapperboard as RawClapperboard,
  File as RawFile,
  FileVideo as RawFileVideo,
  Film as RawFilm,
  Flag as RawFlag,
  HardDrive as RawHardDrive,
  Image as RawImage,
  ImagePlus as RawImagePlus,
  Inbox as RawInbox,
  LayoutList as RawLayoutList,
  LifeBuoy as RawLifeBuoy,
  Lightbulb as RawLightbulb,
  Link2Off as RawLink2Off,
  List as RawList,
  LockOpen as RawLockOpen,
  Maximize as RawMaximize,
  Minimize as RawMinimize,
  Minimize2 as RawMinimize2,
  Minus as RawMinus,
  MoreHorizontal as RawMoreHorizontal,
  Music as RawMusic,
  PackageCheck as RawPackageCheck,
  Pin as RawPin,
  PlayCircle as RawPlayCircle,
  QrCode as RawQrCode,
  Rows3 as RawRows3,
  ScrollText as RawScrollText,
  Share2 as RawShare2,
  Shield as RawShield,
  ShieldAlert as RawShieldAlert,
  Square as RawSquare,
  Star as RawStar,
  Subtitles as RawSubtitles,
  Tag as RawTag,
  Tv as RawTv,
  VolumeX as RawVolumeX,
} from "lucide-react";
import { withAnimatedIcon } from "./AnimatedLucideFallback";

export type { LucideIcon, LucideProps } from "lucide-react";
export { withAnimatedIcon } from "./AnimatedLucideFallback";

// ===== 1. pqoqubbw/icons 原生动态图标（61 个精确同名） =====
export { ActivityIcon as Activity } from "./pqo/activity";
export { ArrowDownIcon as ArrowDown } from "./pqo/arrow-down";
export { ArrowLeftIcon as ArrowLeft } from "./pqo/arrow-left";
export { ArrowRightIcon as ArrowRight } from "./pqo/arrow-right";
export { ArrowUpRightIcon as ArrowUpRight } from "./pqo/arrow-up-right";
export { BellIcon as Bell } from "./pqo/bell";
export { BookmarkPlusIcon as BookmarkPlus } from "./pqo/bookmark-plus";
export { BotIcon as Bot } from "./pqo/bot";
export { CalendarCheckIcon as CalendarCheck } from "./pqo/calendar-check";
export { CalendarDaysIcon as CalendarDays } from "./pqo/calendar-days";
export { CheckIcon as Check } from "./pqo/check";
export { ChevronDownIcon as ChevronDown } from "./pqo/chevron-down";
export { ChevronLeftIcon as ChevronLeft } from "./pqo/chevron-left";
export { ChevronRightIcon as ChevronRight } from "./pqo/chevron-right";
export { ChevronUpIcon as ChevronUp } from "./pqo/chevron-up";
export { ClockIcon as Clock } from "./pqo/clock";
export { CompassIcon as Compass } from "./pqo/compass";
export { CopyIcon as Copy } from "./pqo/copy";
export { CornerDownRightIcon as CornerDownRight } from "./pqo/corner-down-right";
export { DownloadIcon as Download } from "./pqo/download";
export { ExternalLinkIcon as ExternalLink } from "./pqo/external-link";
export { EyeIcon as Eye } from "./pqo/eye";
export { EyeOffIcon as EyeOff } from "./pqo/eye-off";
export { FilePenLineIcon as FilePenLine } from "./pqo/file-pen-line";
export { FileTextIcon as FileText } from "./pqo/file-text";
export { FlameIcon as Flame } from "./pqo/flame";
export { FolderOpenIcon as FolderOpen } from "./pqo/folder-open";
export { HammerIcon as Hammer } from "./pqo/hammer";
export { HeartIcon as Heart } from "./pqo/heart";
export { LanguagesIcon as Languages } from "./pqo/languages";
export { LayersIcon as Layers } from "./pqo/layers";
export { LayoutGridIcon as LayoutGrid } from "./pqo/layout-grid";
export { Link2Icon as Link2 } from "./pqo/link-2";
export { LockIcon as Lock } from "./pqo/lock";
export { Maximize2Icon as Maximize2 } from "./pqo/maximize-2";
export { MenuIcon as Menu } from "./pqo/menu";
export { MessageCircleIcon as MessageCircle } from "./pqo/message-circle";
export { MessageSquareIcon as MessageSquare } from "./pqo/message-square";
export { MessageSquarePlusIcon as MessageSquarePlus } from "./pqo/message-square-plus";
export { PlayIcon as Play } from "./pqo/play";
export { PlusIcon as Plus } from "./pqo/plus";
export { RadioIcon as Radio } from "./pqo/radio";
export { RefreshCWIcon as RefreshCw } from "./pqo/refresh-cw";
export { RotateCCWIcon as RotateCcw } from "./pqo/rotate-ccw";
export { RotateCWIcon as RotateCw } from "./pqo/rotate-cw";
export { SearchIcon as Search } from "./pqo/search";
export { SendIcon as Send } from "./pqo/send";
export { SettingsIcon as Settings } from "./pqo/settings";
export { ShieldCheckIcon as ShieldCheck } from "./pqo/shield-check";
export { SlidersHorizontalIcon as SlidersHorizontal } from "./pqo/sliders-horizontal";
export { SmileIcon as Smile } from "./pqo/smile";
export { SmilePlusIcon as SmilePlus } from "./pqo/smile-plus";
export { SparklesIcon as Sparkles } from "./pqo/sparkles";
export { TrendingUpIcon as TrendingUp } from "./pqo/trending-up";
export { UploadIcon as Upload } from "./pqo/upload";
export { UserIcon as User } from "./pqo/user";
export { UsersIcon as Users } from "./pqo/users";
export { WifiIcon as Wifi } from "./pqo/wifi";
export { WrenchIcon as Wrench } from "./pqo/wrench";
export { XIcon as X } from "./pqo/x";
export { ZapIcon as Zap } from "./pqo/zap";

// ===== 2. pqoqubbw/icons 同义映射与常用扩展动态图标（27 + 4 个） =====
export { BadgeAlertIcon as AlertTriangle } from "./pqo/badge-alert";
export { BanIcon as Ban } from "./pqo/ban";
export { CalendarDaysIcon as Calendar } from "./pqo/calendar-days";
export { ChartBarIncreasingIcon as ChartBar } from "./pqo/chart-bar-increasing";
export { CircleCheckIcon as CheckCircle2 } from "./pqo/circle-check";
export { ClipboardCheckIcon as Clipboard } from "./pqo/clipboard-check";
export { CloudSyncIcon as Cloud } from "./pqo/cloud-sync";
export { DatabaseBackupIcon as Database } from "./pqo/database-backup";
export { SquarePenIcon as Edit3 } from "./pqo/square-pen";
export { FilePenLineIcon as FileEdit } from "./pqo/file-pen-line";
export { FlaskIcon as FlaskConical } from "./pqo/flask";
export { FoldersIcon as Folder } from "./pqo/folders";
export { EarthIcon as Globe } from "./pqo/earth";
export { EarthIcon as Globe2 } from "./pqo/earth";
export { HomeIcon as House } from "./pqo/home";
export { CircleHelpIcon as Info } from "./pqo/circle-help";
export { KeyIcon as KeyRound } from "./pqo/key";
export { LayoutPanelTopIcon as LayoutDashboard } from "./pqo/layout-panel-top";
export { LoaderCircleIcon as Loader2 } from "./pqo/loader-circle";
export { LogoutIcon as LogOut } from "./pqo/logout";
export { MailCheckIcon as Mail } from "./pqo/mail-check";
export { MonitorCheckIcon as Monitor } from "./pqo/monitor-check";
export { MoonIcon as Moon } from "./pqo/moon";
export { PaletteIcon as Palette } from "./pqo/palette";
export { SquarePenIcon as Pencil } from "./pqo/square-pen";
export { CogIcon as Settings2 } from "./pqo/cog";
export { SmartphoneNfcIcon as Smartphone } from "./pqo/smartphone-nfc";
export { SunIcon as Sun } from "./pqo/sun";
export { UpvoteIcon as ThumbsUp } from "./pqo/upvote";
export { DeleteIcon as Trash2 } from "./pqo/delete";
export { UserCheckIcon as UserCheck } from "./pqo/user-check";
export { UsersRoundIcon as UserRound } from "./pqo/users-round";
export { VolumeIcon as Volume2 } from "./pqo/volume";

// ===== 3. pqoqubbw/icons 尚未收录的图标（统一弹簧微动效兜底） =====
export const Bug = withAnimatedIcon(RawBug, "tilt", "Bug");
export const Building2 = withAnimatedIcon(RawBuilding2, "pop", "Building2");
export const CalendarPlus = withAnimatedIcon(RawCalendarPlus, "pop", "CalendarPlus");
export const Camera = withAnimatedIcon(RawCamera, "pop", "Camera");
export const Captions = withAnimatedIcon(RawCaptions, "pop", "Captions");
export const CircleMinus = withAnimatedIcon(RawCircleMinus, "pop", "CircleMinus");
export const Clapperboard = withAnimatedIcon(RawClapperboard, "tilt", "Clapperboard");
export const File = withAnimatedIcon(RawFile, "nudge", "File");
export const FileVideo = withAnimatedIcon(RawFileVideo, "pop", "FileVideo");
export const Film = withAnimatedIcon(RawFilm, "tilt", "Film");
export const Flag = withAnimatedIcon(RawFlag, "tilt", "Flag");
export const HardDrive = withAnimatedIcon(RawHardDrive, "pop", "HardDrive");
export const Image = withAnimatedIcon(RawImage, "pop", "Image");
export const ImagePlus = withAnimatedIcon(RawImagePlus, "pop", "ImagePlus");
export const Inbox = withAnimatedIcon(RawInbox, "nudge", "Inbox");
export const LayoutList = withAnimatedIcon(RawLayoutList, "pop", "LayoutList");
export const LifeBuoy = withAnimatedIcon(RawLifeBuoy, "tilt", "LifeBuoy");
export const Lightbulb = withAnimatedIcon(RawLightbulb, "pulse", "Lightbulb");
export const Link2Off = withAnimatedIcon(RawLink2Off, "tilt", "Link2Off");
export const List = withAnimatedIcon(RawList, "pop", "List");
export const LockOpen = withAnimatedIcon(RawLockOpen, "pop", "LockOpen");
export const Maximize = withAnimatedIcon(RawMaximize, "pop", "Maximize");
export const Minimize = withAnimatedIcon(RawMinimize, "pop", "Minimize");
export const Minimize2 = withAnimatedIcon(RawMinimize2, "pop", "Minimize2");
export const Minus = withAnimatedIcon(RawMinus, "pop", "Minus");
export const MoreHorizontal = withAnimatedIcon(RawMoreHorizontal, "pop", "MoreHorizontal");
export const Music = withAnimatedIcon(RawMusic, "nudge", "Music");
export const PackageCheck = withAnimatedIcon(RawPackageCheck, "pop", "PackageCheck");
export const Pin = withAnimatedIcon(RawPin, "tilt", "Pin");
export const PlayCircle = withAnimatedIcon(RawPlayCircle, "pop", "PlayCircle");
export const QrCode = withAnimatedIcon(RawQrCode, "pop", "QrCode");
export const Rows3 = withAnimatedIcon(RawRows3, "pop", "Rows3");
export const ScrollText = withAnimatedIcon(RawScrollText, "nudge", "ScrollText");
export const Share2 = withAnimatedIcon(RawShare2, "nudge", "Share2");
export const Shield = withAnimatedIcon(RawShield, "pop", "Shield");
export const ShieldAlert = withAnimatedIcon(RawShieldAlert, "pulse", "ShieldAlert");
export const Square = withAnimatedIcon(RawSquare, "pop", "Square");
export const Star = withAnimatedIcon(RawStar, "pulse", "Star");
export const Subtitles = withAnimatedIcon(RawSubtitles, "pop", "Subtitles");
export const Tag = withAnimatedIcon(RawTag, "tilt", "Tag");
export const Tv = withAnimatedIcon(RawTv, "pop", "Tv");
export const VolumeX = withAnimatedIcon(RawVolumeX, "tilt", "VolumeX");
