import { AccountAccessService } from './account-access.service';
import { HttpClient } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Router } from '@angular/router';
import { BehaviorSubject, Observable, tap } from 'rxjs';

import { environment } from '../../../environments/environment';
import { LoginRequest, LoginResponse, RegisterRequest, UserResponse } from '../models/api.models';

@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly access = inject(AccountAccessService);
  private readonly http = inject(HttpClient);
  private readonly router = inject(Router);
  private readonly tokenKey = 'margomarket.accessToken';
  private readonly userKey = 'margomarket.user';
  private readonly userSubject = new BehaviorSubject<UserResponse | null>(this.readUser());

  readonly user$ = this.userSubject.asObservable();

  get token(): string | null {
    return localStorage.getItem(this.tokenKey);
  }

  get currentUser(): UserResponse | null { return this.userSubject.value; }

  get isLoggedIn(): boolean {
    return Boolean(this.token);
  }

  login(request: LoginRequest): Observable<LoginResponse> {
    return this.http.post<LoginResponse>(`${environment.apiUrl}/auth/login`, request).pipe(
      tap((response) => this.storeSession(response))
    );
  }

  register(request: RegisterRequest): Observable<UserResponse> {
    return this.http.post<UserResponse>(`${environment.apiUrl}/auth/register`, request);
  }

  verifyEmail(request: { email: string; code: string }): Observable<void> {
    return this.http.post<void>(`${environment.apiUrl}/auth/verify-email`, request);
  }

  refreshMe(): Observable<UserResponse> {
    return this.http.get<UserResponse>(`${environment.apiUrl}/auth/me`).pipe(
      tap((user) => this.storeUser(user))
    );
  }

  changeDisplayName(request: { displayName: string; currentPassword: string }): Observable<UserResponse> {
    return this.http.put<UserResponse>(`${environment.apiUrl}/auth/me/display-name`, request).pipe(
      tap((user) => this.storeUser(user))
    );
  }

  changePassword(request: { currentPassword: string; newPassword: string }): Observable<void> {
    return this.http.put<void>(`${environment.apiUrl}/auth/me/password`, request);
  }

  logout(): void {
    this.access.clear();
    localStorage.removeItem(this.tokenKey);
    localStorage.removeItem(this.userKey);
    this.userSubject.next(null);
    void this.router.navigate(['/items']);
  }

  private storeSession(response: LoginResponse): void {
    localStorage.setItem(this.tokenKey, response.accessToken);
    this.storeUser(response.user);
  }

  private storeUser(user: UserResponse): void {
    localStorage.setItem(this.userKey, JSON.stringify(user));
    this.userSubject.next(user);
  }

  private readUser(): UserResponse | null {
    if (!localStorage.getItem(this.tokenKey)) {
      localStorage.removeItem(this.userKey);
      return null;
    }
    const raw = localStorage.getItem(this.userKey);

    if (!raw) {
      return null;
    }

    try {
      return JSON.parse(raw) as UserResponse;
    } catch {
      localStorage.removeItem(this.userKey);
      return null;
    }
  }
}
