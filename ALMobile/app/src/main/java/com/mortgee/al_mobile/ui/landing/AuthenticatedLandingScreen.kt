package com.mortgee.al_mobile.ui.landing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.mortgee.al_mobile.R
import com.mortgee.al_mobile.data.model.BackendRole
import com.mortgee.al_mobile.data.session.SessionKey
import com.mortgee.al_mobile.data.session.SessionState
import com.mortgee.al_mobile.ui.theme.ALMobileTheme

/**
 * Shared authenticated landing screen displaying session status and user profile details.
 *
 * Displays user profile information (uid, email, display_name, role, first_name, last_name, phone_number, createdAt, updatedAt)
 * when an authenticated session is active.
 * Provides an optional session exit action ([onSignOut]) and an optional borrower mortgage
 * application entry action ([onStartLoanApplication]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuthenticatedLandingScreen(
    modifier: Modifier = Modifier,
    authenticatedState: SessionState.Authenticated? = null,
    onSignOut: (() -> Unit)? = null,
    onStartLoanApplication: (() -> Unit)? = null,
    onViewApplicationStatuses: (() -> Unit)? = null,
    onRateService: (() -> Unit)? = null,
    onOpenSupport: (() -> Unit)? = null,
    onCheckPropertyValue: (() -> Unit)? = null,
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(text = "Authenticated Landing") },
                actions = {
                    if (onSignOut != null) {
                        IconButton(onClick = onSignOut) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ExitToApp,
                                contentDescription = "Sign Out"
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "Session Active",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 16.dp)
                    )

                    Text(
                        text = "Session Established",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        textAlign = TextAlign.Center
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    Text(
                        text = "Welcome! You are currently signed in with a verified session.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )

                    val borrower = authenticatedState?.role == BackendRole.BORROWER
                    Column(
                        modifier = Modifier.padding(top = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (borrower && onStartLoanApplication != null) {
                            Button(onClick = onStartLoanApplication, modifier = Modifier.fillMaxWidth()) {
                                Text(text = "Apply for a mortgage")
                            }
                        }
                        if (borrower && onViewApplicationStatuses != null) {
                            Button(onClick = onViewApplicationStatuses, modifier = Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.application_status_view))
                            }
                        }
                        if (borrower && onRateService != null) {
                            Button(onClick = onRateService, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.review_title))
                            }
                        }
                        if (borrower && onCheckPropertyValue != null) {
                            Button(onClick = onCheckPropertyValue, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.property_valuation_entry))
                            }
                        }
                        if (borrower && onOpenSupport != null) {
                            Button(
                                onClick = onOpenSupport,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.support_title))
                            }
                        }
                        if (onSignOut != null) {
                            Button(onClick = onSignOut, modifier = Modifier.fillMaxWidth()) {
                                Text(text = "Sign Out")
                            }
                        }
                    }
                }
            }

            if (authenticatedState != null) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Person,
                                contentDescription = "User Profile",
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                            Text(
                                text = "User Profile Details",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }

                        HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                        ProfileDetailRow(label = "UID", value = authenticatedState.uid)
                        ProfileDetailRow(label = "Email", value = authenticatedState.email)
                        ProfileDetailRow(label = "Role", value = authenticatedState.role.value)
                        authenticatedState.displayName?.let { ProfileDetailRow(label = "Display Name", value = it) }
                        authenticatedState.firstName?.let { ProfileDetailRow(label = "First Name", value = it) }
                        authenticatedState.lastName?.let { ProfileDetailRow(label = "Last Name", value = it) }
                        authenticatedState.phoneNumber?.let { ProfileDetailRow(label = "Phone Number", value = it) }
                        authenticatedState.createdAt?.let { ProfileDetailRow(label = "Created At", value = it) }
                        authenticatedState.updatedAt?.let { ProfileDetailRow(label = "Updated At", value = it) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileDetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Preview(showBackground = true)
@Composable
fun AuthenticatedLandingScreenBorrowerPreview() {
    ALMobileTheme {
        AuthenticatedLandingScreen(
            authenticatedState = SessionState.Authenticated(
                key = SessionKey(uid = "borrower-1", generation = 1L),
                uid = "borrower-1",
                email = "borrower@example.com",
                role = BackendRole.BORROWER,
                displayName = "Alex Murphy",
                firstName = "Alex",
                lastName = "Murphy",
                phoneNumber = "+353 87 123 4567",
            ),
            onSignOut = {},
            onStartLoanApplication = {},
            onViewApplicationStatuses = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
fun AuthenticatedLandingScreenDefaultPreview() {
    ALMobileTheme {
        AuthenticatedLandingScreen()
    }
}
