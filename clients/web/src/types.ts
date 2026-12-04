export type RecordingMode = 'OFF' | 'CONTINUOUS' | 'SCHEDULED';
export interface Camera {
  id: string; name: string; groupName: string; rtspUrl: string; subStreamUrl: string;
  onvifUrl: string; username: string; hasPassword: boolean; enabled: boolean;
  recordingMode: RecordingMode; retentionDays: number; timezone: string;
  scheduleStart: string; scheduleEnd: string; scheduleDays: number[];
  status?: string; createdAt: string; updatedAt: string;
}
export type CameraInput = Omit<Camera, 'id' | 'hasPassword' | 'createdAt' | 'updatedAt' | 'status'> & {password: string};
export interface StreamInfo {cameraId: string; status: string; path: string; whepUrl: string; hlsUrl: string; token: string; expiresAt: string; message?: string}
export interface StreamState {status: string; recording: boolean; tracks: string[]; bytesReceived: number}
export interface RecordingSegment {id: string; cameraId: string; start: string; end: string; duration: number; bytes: number; playbackUrl: string}
export interface ExportJob {id: string; cameraId?: string; start?: string; end?: string; status: 'QUEUED' | 'RUNNING' | 'COMPLETED' | 'FAILED'; createdAt: string; progress: number; message?: string; downloadUrl?: string}
export interface StorageSummary {totalBytes: number; usableBytes: number; recordingBytes: number; reservePercent: number; retentionEnabled: boolean; pools: {id: string; name: string; path: string; totalBytes: number; usableBytes: number; recordingBytes: number; available: boolean}[]; warnings: string[]}
export interface SystemSummary {version: string; serverRecordingEnabled: boolean; mediaOnline: boolean; mediaVersion: string; cameraCount: number; onlineCount: number; recordingCount: number; storage: Pick<StorageSummary,'totalBytes'|'usableBytes'|'recordingBytes'|'reservePercent'> & {warnings?:string[]}; warnings: string[]}
export interface OnvifDevice {endpoint: string; name: string; addresses: string[]; scopes: string[]}
export interface OnvifProfile {token: string; name: string; rtspUrl: string; width?: number; height?: number}

export interface ControlProfile {profileToken:string; name:string; ptz:boolean; audioInput:boolean; audioOutput:boolean}
export interface DeviceCapabilities {onvif:boolean;eventService:boolean;profiles:ControlProfile[];talkImplemented:boolean}
export interface PtzPreset {token:string;name:string}
export interface AlarmRule {cameraId:string;enabled:boolean;motion:boolean;tamper:boolean;connection:boolean;cooldownSeconds:number}
export interface AlarmEvent {id:string;cameraId:string;cameraName:string;kind:'AI_DETECTION'|'MOTION'|'TAMPER'|'EVENT_UNREACHABLE'|'EVENT_RECOVERED'|'STREAM_LOST'|'STREAM_RECOVERED';topic:string;eventAt:string;receivedAt:string;acknowledgedAt?:string|null}
export interface EventHealth {state:string;failures:number;lastSuccess?:string;error:string}
