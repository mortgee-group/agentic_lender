import { expect } from "chai";
import { network } from "hardhat";
import { createHash } from "node:crypto";

// Use the Hardhat 3 network API to create an isolated test blockchain.
const { ethers } = await network.create();

describe("LoanNote", function () {

  // Deploy a fresh contract for each test to isolate blockchain state.
  async function deployLoanNote() {
    const [owner, otherAccount] = await ethers.getSigners();

    const loanNote = await ethers.deployContract("LoanNote");
    await loanNote.waitForDeployment();

    // Representative approved mortgage used throughout the tests.
    const loan = {
      applicationHash: ethers.id("application-123"),
      tokenOwner: owner.address,
      principal: 25000000n, // €250,000 represented in cents.
      aprBasisPoints: 450n, // 4.50% APR.
      termMonths: 360n, // 30-year mortgage.
      borrowerPublicId: ethers.id("borrower-123"),
      auditHash: `0x${createHash("sha256")
        .update("example lending evidence")
        .digest("hex")}`,
    };

    return { loanNote, owner, otherAccount, loan };
  }

  // ---------------------------------------------------------
  // Mortgage tokenization
  // ---------------------------------------------------------

  it("should allow the contract owner to tokenize a mortgage", async function () {
    const { loanNote, loan } = await deployLoanNote();

    // Mint the mortgage token using the authorised account.
    await loanNote.tokenizeLoan(
      loan.applicationHash,
      loan.tokenOwner,
      loan.principal,
      loan.aprBasisPoints,
      loan.termMonths,
      loan.borrowerPublicId,
      loan.auditHash
    );

    // The first mortgage should receive token ID 1.
    expect(await loanNote.ownerOf(1n)).to.equal(loan.tokenOwner);
  });

  it("should store the correct mortgage information", async function () {
    const { loanNote, loan } = await deployLoanNote();

    await loanNote.tokenizeLoan(
      loan.applicationHash,
      loan.tokenOwner,
      loan.principal,
      loan.aprBasisPoints,
      loan.termMonths,
      loan.borrowerPublicId,
      loan.auditHash
    );

    const storedLoan = await loanNote.loans(1n);

    expect(storedLoan.principal).to.equal(loan.principal);
    expect(storedLoan.aprBasisPoints).to.equal(loan.aprBasisPoints);
    expect(storedLoan.termMonths).to.equal(loan.termMonths);
    expect(storedLoan.borrowerPublicId).to.equal(loan.borrowerPublicId);
    expect(storedLoan.auditHash).to.equal(loan.auditHash);
    expect(storedLoan.issuedAt).to.be.greaterThan(0n);
  });

  it("should prevent duplicate mortgage tokenization", async function () {
    const { loanNote, loan } = await deployLoanNote();

    await loanNote.tokenizeLoan(
      loan.applicationHash,
      loan.tokenOwner,
      loan.principal,
      loan.aprBasisPoints,
      loan.termMonths,
      loan.borrowerPublicId,
      loan.auditHash
    );

    // The same application must never produce another mortgage token.
    await expect(
      loanNote.tokenizeLoan(
        loan.applicationHash,
        loan.tokenOwner,
        loan.principal,
        loan.aprBasisPoints,
        loan.termMonths,
        loan.borrowerPublicId,
        loan.auditHash
      )
    ).to.be.revertedWith("Application already tokenized");
  });

  // ---------------------------------------------------------
  // Contract authorisation and security
  // ---------------------------------------------------------

  it("should reject tokenization by an unauthorized account", async function () {
    const { loanNote, otherAccount, loan } = await deployLoanNote();

    // Only the contract owner has permission to issue mortgage tokens.
    await expect(
      loanNote.connect(otherAccount).tokenizeLoan(
        loan.applicationHash,
        loan.tokenOwner,
        loan.principal,
        loan.aprBasisPoints,
        loan.termMonths,
        loan.borrowerPublicId,
        loan.auditHash
      )
    ).to.be.revertedWithCustomError(
      loanNote,
      "OwnableUnauthorizedAccount"
    );
  });

  it("should reject a mortgage with zero principal", async function () {
    const { loanNote, loan } = await deployLoanNote();

    await expect(
      loanNote.tokenizeLoan(
        loan.applicationHash,
        loan.tokenOwner,
        0n,
        loan.aprBasisPoints,
        loan.termMonths,
        loan.borrowerPublicId,
        loan.auditHash
      )
    ).to.be.revertedWith("Principal must be positive");
  });

  it("should reject a mortgage with zero term", async function () {
    const { loanNote, loan } = await deployLoanNote();

    await expect(
      loanNote.tokenizeLoan(
        loan.applicationHash,
        loan.tokenOwner,
        loan.principal,
        loan.aprBasisPoints,
        0n,
        loan.borrowerPublicId,
        loan.auditHash
      )
    ).to.be.revertedWith("Term must be positive");
  });

  it("should prevent mortgage token transfers", async function () {
    const { loanNote, owner, otherAccount, loan } =
      await deployLoanNote();

    await loanNote.tokenizeLoan(
      loan.applicationHash,
      loan.tokenOwner,
      loan.principal,
      loan.aprBasisPoints,
      loan.termMonths,
      loan.borrowerPublicId,
      loan.auditHash
    );

    // Mortgage tokens remain associated with their original holder.
    await expect(
      loanNote.transferFrom(owner.address, otherAccount.address, 1n)
    ).to.be.revertedWith("Loan tokens are non-transferable");
  });

  // ---------------------------------------------------------
  // Blockchain audit registry
  // ---------------------------------------------------------

  it("should emit the correct audit registry event", async function () {
    const { loanNote, loan } = await deployLoanNote();

    // The minting event must associate the application, token ID
    // and original SHA-256 audit commitment.
    await expect(
      loanNote.tokenizeLoan(
        loan.applicationHash,
        loan.tokenOwner,
        loan.principal,
        loan.aprBasisPoints,
        loan.termMonths,
        loan.borrowerPublicId,
        loan.auditHash
      )
    ).to.emit(loanNote, "LoanTokenized")
      .withArgs(
        1n,
        loan.applicationHash,
        loan.auditHash
      );
  });

  it("should produce a successful tokenization transaction receipt", async function () {
    const { loanNote, loan } = await deployLoanNote();

    const transaction = await loanNote.tokenizeLoan(
      loan.applicationHash,
      loan.tokenOwner,
      loan.principal,
      loan.aprBasisPoints,
      loan.termMonths,
      loan.borrowerPublicId,
      loan.auditHash
    );

    // Wait for confirmation and inspect the actual transaction receipt.
    const receipt = await transaction.wait();

    expect(receipt).to.not.equal(null);
    expect(receipt!.status).to.equal(1);
    expect(receipt!.hash).to.equal(transaction.hash);
    expect(receipt!.to).to.equal(await loanNote.getAddress());
    expect(receipt!.blockNumber).to.be.greaterThan(0);
    expect(receipt!.gasUsed).to.be.greaterThan(0n);
  });

  it("should record the application in the tokenization registry", async function () {
    const { loanNote, loan } = await deployLoanNote();

    // An application must not be registered before tokenization.
    expect(
      await loanNote.tokenizedApplications(loan.applicationHash)
    ).to.equal(false);

    await loanNote.tokenizeLoan(
      loan.applicationHash,
      loan.tokenOwner,
      loan.principal,
      loan.aprBasisPoints,
      loan.termMonths,
      loan.borrowerPublicId,
      loan.auditHash
    );

    expect(
      await loanNote.tokenizedApplications(loan.applicationHash)
    ).to.equal(true);
  });

  it("should assign unique sequential token IDs to different mortgages", async function () {
    const { loanNote, owner, loan } = await deployLoanNote();

    const secondApplicationHash = ethers.id("application-456");

    await loanNote.tokenizeLoan(
      loan.applicationHash,
      loan.tokenOwner,
      loan.principal,
      loan.aprBasisPoints,
      loan.termMonths,
      loan.borrowerPublicId,
      loan.auditHash
    );

    await expect(
      loanNote.tokenizeLoan(
        secondApplicationHash,
        loan.tokenOwner,
        loan.principal,
        loan.aprBasisPoints,
        loan.termMonths,
        loan.borrowerPublicId,
        loan.auditHash
      )
    ).to.emit(loanNote, "LoanTokenized")
      .withArgs(
        2n,
        secondApplicationHash,
        loan.auditHash
      );

    expect(await loanNote.ownerOf(1n)).to.equal(owner.address);
    expect(await loanNote.ownerOf(2n)).to.equal(owner.address);
    expect(await loanNote.balanceOf(owner.address)).to.equal(2n);
  });

  // ---------------------------------------------------------
  // Invalid audit registry data
  // ---------------------------------------------------------

  it("should reject a zero application hash", async function () {
    const { loanNote, loan } = await deployLoanNote();

    await expect(
      loanNote.tokenizeLoan(
        ethers.ZeroHash,
        loan.tokenOwner,
        loan.principal,
        loan.aprBasisPoints,
        loan.termMonths,
        loan.borrowerPublicId,
        loan.auditHash
      )
    ).to.be.revertedWith("Invalid application hash");
  });

  it("should reject a zero borrower identifier", async function () {
    const { loanNote, loan } = await deployLoanNote();

    await expect(
      loanNote.tokenizeLoan(
        loan.applicationHash,
        loan.tokenOwner,
        loan.principal,
        loan.aprBasisPoints,
        loan.termMonths,
        ethers.ZeroHash,
        loan.auditHash
      )
    ).to.be.revertedWith("Invalid borrower identifier");
  });

  it("should reject a zero audit hash", async function () {
    const { loanNote, loan } = await deployLoanNote();

    // Every mortgage token must contain an audit commitment.
    await expect(
      loanNote.tokenizeLoan(
        loan.applicationHash,
        loan.tokenOwner,
        loan.principal,
        loan.aprBasisPoints,
        loan.termMonths,
        loan.borrowerPublicId,
        ethers.ZeroHash
      )
    ).to.be.revertedWith("Invalid audit hash");
  });

  it("should reject a zero token owner address", async function () {
    const { loanNote, loan } = await deployLoanNote();

    await expect(
      loanNote.tokenizeLoan(
        loan.applicationHash,
        ethers.ZeroAddress,
        loan.principal,
        loan.aprBasisPoints,
        loan.termMonths,
        loan.borrowerPublicId,
        loan.auditHash
      )
    ).to.be.revertedWith("Invalid token owner");
  });

  // ---------------------------------------------------------
  // Audit commitment integrity
  // ---------------------------------------------------------

  it("should preserve the original audit record after a rejected duplicate mint", async function () {
    const { loanNote, owner, loan } = await deployLoanNote();

    await loanNote.tokenizeLoan(
      loan.applicationHash,
      loan.tokenOwner,
      loan.principal,
      loan.aprBasisPoints,
      loan.termMonths,
      loan.borrowerPublicId,
      loan.auditHash
    );

    const originalLoan = await loanNote.loans(1n);

    const modifiedAuditHash = `0x${createHash("sha256")
      .update("modified lending evidence")
      .digest("hex")}`;

    // Attempt to replace the original audit commitment by
    // tokenizing the same mortgage with modified evidence.
    await expect(
      loanNote.tokenizeLoan(
        loan.applicationHash,
        loan.tokenOwner,
        loan.principal + 100000n,
        loan.aprBasisPoints,
        loan.termMonths,
        loan.borrowerPublicId,
        modifiedAuditHash
      )
    ).to.be.revertedWith("Application already tokenized");

    const storedLoan = await loanNote.loans(1n);

    // The failed request must leave the existing loan unchanged.
    expect(storedLoan.principal).to.equal(originalLoan.principal);
    expect(storedLoan.aprBasisPoints).to.equal(originalLoan.aprBasisPoints);
    expect(storedLoan.termMonths).to.equal(originalLoan.termMonths);
    expect(storedLoan.borrowerPublicId).to.equal(originalLoan.borrowerPublicId);
    expect(storedLoan.auditHash).to.equal(originalLoan.auditHash);
    expect(storedLoan.issuedAt).to.equal(originalLoan.issuedAt);

    expect(await loanNote.balanceOf(owner.address)).to.equal(1n);
  });

  it("should preserve independent audit commitments for different mortgages", async function () {
    const { loanNote, loan } = await deployLoanNote();

    const secondApplicationHash = ethers.id("application-456");
    const secondBorrowerId = ethers.id("borrower-456");

    const secondAuditHash = `0x${createHash("sha256")
      .update("different mortgage lending evidence")
      .digest("hex")}`;

    await loanNote.tokenizeLoan(
      loan.applicationHash,
      loan.tokenOwner,
      loan.principal,
      loan.aprBasisPoints,
      loan.termMonths,
      loan.borrowerPublicId,
      loan.auditHash
    );

    await loanNote.tokenizeLoan(
      secondApplicationHash,
      loan.tokenOwner,
      18000000n,
      400n,
      300n,
      secondBorrowerId,
      secondAuditHash
    );

    const firstLoan = await loanNote.loans(1n);
    const secondLoan = await loanNote.loans(2n);

    // Creating another mortgage must not overwrite the first
    // mortgage's audit commitment.
    expect(firstLoan.auditHash).to.equal(loan.auditHash);
    expect(secondLoan.auditHash).to.equal(secondAuditHash);

    expect(firstLoan.auditHash).to.not.equal(secondLoan.auditHash);

    expect(firstLoan.borrowerPublicId).to.equal(loan.borrowerPublicId);
    expect(secondLoan.borrowerPublicId).to.equal(secondBorrowerId);

    expect(
      await loanNote.tokenizedApplications(loan.applicationHash)
    ).to.equal(true);

    expect(
      await loanNote.tokenizedApplications(secondApplicationHash)
    ).to.equal(true);
  });

});
