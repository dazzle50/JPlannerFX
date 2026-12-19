/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.plan.schedule;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.DoubleConsumer;
import java.util.function.Function;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.PlanValidationFailure.InvalidInput;
import rjc.jplanner.plan.PlanValidationFailure.InvalidStructure;
import rjc.jplanner.plan.TimeSpan;
import rjc.jplanner.plan.TimeSpan.Unit;
import rjc.jplanner.plan.calendars.Calendar;
import rjc.jplanner.plan.calendars.WorkingCalendar;
import rjc.jplanner.plan.days.DayType;
import rjc.jplanner.plan.days.DayType.Direction;
import rjc.jplanner.plan.days.WorkPeriod;
import rjc.jplanner.plan.resources.Resource;
import rjc.jplanner.plan.tasks.Dependency;
import rjc.jplanner.plan.tasks.Dependency.DependencyType;
import rjc.jplanner.plan.tasks.SummaryLinks;
import rjc.jplanner.plan.tasks.Task;
import rjc.jplanner.plan.tasks.TaskCalculatedValues;
import rjc.jplanner.plan.tasks.TaskResources;
import rjc.jplanner.plan.tasks.TaskTiming;
import rjc.jplanner.plan.tasks.TaskType;
import rjc.jplanner.plan.tasks.Tasks;
import rjc.table.Utils;
import rjc.table.data.types.Date;
import rjc.table.data.types.DateTime;
import rjc.table.data.types.Time;

/*************************************************************************************************/
/******************** Prepares supported tasks and calculates bounded task dates *****************/
/*************************************************************************************************/

final class TaskDateCalculation
{
  private static final int                         MAX_DATE_TASKS        = 1_000;                   // task limit
  private static final long                        MAX_CALENDAR_WORK     = 1_000_000;               // visit limit
  private static final int                         MAX_LEAD_TRIALS       = 24;                      // distinct eligibility profiles per component
  private static final int                         MAX_CONTENTION_TRIALS = 4;                       // optional repair trials per component

  private static final Comparator<TaskState>       STATE_ORDER           = Comparator
      .comparingInt( ( TaskState state ) -> state.m_priority ).reversed()
      .thenComparingInt( state -> state.m_taskNumber );                                             // precedence among eligible tasks
  private static final Comparator<NamedAssignment> ASSIGNMENT_ORDER      = Comparator
      .comparing( assignment -> assignment.m_task, STATE_ORDER );                                   // same precedence on every resource

  private final DateTime                           m_planStart;                                     // plan default start captured for this invocation
  private final WorkingCalendar                    m_calendar;                                      // budgeted project calendar
  private final Calendar                           m_projectCalendar;                               // validated calendar for independent diagnostics
  private final SummaryCalculation                 m_summaries;                                     // staged project and outline summaries
  private final SummaryLinks                       m_summaryLinks;                                  // projected outline dependency graph
  private final SummaryProfile                     m_summaryProfile;                                // bounds for this private pass
  private final IdentityHashMap<Task, TaskState>   m_statesByTask;                                  // task identity lookup for the selected timeline
  private List<TaskState>                          m_orderedTasks;                                  // selected task states in dependency-ready order
  private final List<NamedResource>                m_namedResources;                                // active resource requests in plan order
  private final Resource                           m_unassigned;                                    // resource zero for the allocation store
  private final int                                m_maxPeriods;                                    // largest referenced day-type period count
  private final long                               m_calendarSearches;                              // bounded searches required by supported inputs
  private final long                               m_baseWork;                                      // row, dependency and calendar configuration visits
  private final boolean                            m_hasFixedWork;                                  // shared timeline required by this plan
  private final boolean                            m_needsCoordinatedAllocation;                    // coupled allocation needed across resources
  private final boolean                            m_countCalendarWork;                             // per-date accounting for automatic runs
  private final List<TaskState>                    m_leadSuccessors      = new ArrayList<>();       // successors whose lead needs a trial
  private final List<TaskState>                    m_deferredFinishTasks = new ArrayList<>();       // successors whose finish links need a trial
  private final Map<Integer, DateTime>             m_trialStarts;                                   // trial eligibility dates, or null for the safe fallback
  private final Postponement                       m_postponement;                                  // optional later eligibility for one task
  private final Set<Integer>                       m_trialBookings;                                 // deferred task rows booked in this private replay
  private boolean                                  m_hasEarlyBoundaries;                            // mixed plan needs dates before timeline events
  private final ScheduleWorkBudget                 m_workBudget;                                    // shared limits for the fallback and its replays
  private int                                      m_leadTrialCount;                                // allocation replays attempted for ordinary links
  private int                                      m_contentionTrialCount;                          // allocation replays attempted for contention repair
  private List<LeadComponent>                      m_leadComponents      = List.of();               // components and trials from the ordinary search
  private int                                      m_summaryTrialCount;                             // candidate summary profiles replayed
  private long                                     m_leadTrialTaskVisits;                           // task rows in those replays
  private AdmittedCalculation<?>                   m_admission;                                     // current validated calculation, if any
  private boolean                                  m_calculationStarted;                            // staged task state has been used
  private AllocationStore                          m_allocations         = AllocationStore.empty(); // finalised intervals for this staged result

  // strongest finish bound and the first predecessor link that supplies it
  private record FinishBound( DateTime date, Dependency dependency )
  {
  }

  // verified dates-first window; possibleWorkEnd is unbounded when normal completion is unknown
  private record ReservationWindow( long start, long workEnd, long release, long possibleWorkEnd )
  {
  }

  // staged results, measured intervals and the first expected failure from the same pass
  record StagedResults<T>( Map<Task, T> results, IllegalArgumentException firstFailure, AllocationStore allocations )
  {
  }

  // work spent searching for resource-dependent leads, including the initial fallback
  record LeadSearchWork( int trials, long replayedTasks, long calendarVisits, int intervalWork, int contentionTrials )
  {
  }

  // eligible dates suggested by one timeline and whether it satisfied every speculative lead
  private record LeadTrial( boolean valid, int validatedStarts, Map<Integer, DateTime> shifted,
      Map<Integer, DateTime> boundaries, Map<Task, LeadIssue> issues )
  {
  }

  // evidence explaining an unresolved lead, including a fixed-date conflict observed in a trial
  private record LeadIssue( Dependency link, DateTime boundary, DateTime requiredStart, boolean fixedConflict )
  {
  }

  // dates and physical rows selected together from a verified replay
  private record VerifiedReplay( Map<Task, TaskState> states, AllocationStore allocations, ReplayCandidate candidate )
  {
  }

  // later eligibility for one ordinary ASAP task in a contention replay
  private record Postponement( TaskState blocker, DateTime floor )
  {
  }

  // one allocation trial for the selected dates and deferred bookings
  private record ReplayCandidate( Map<Integer, DateTime> profile, Set<Integer> bookings, Postponement postponement )
  {
    /**************************************** constructor ******************************************/
    private ReplayCandidate( Map<Integer, DateTime> profile, Set<Integer> bookings )
    {
      // ordinary link replays never postpone work to repair contention
      this( profile, bookings, null );
    }
  }

  // diagnostic evidence, including conflicts between dates that allocation cannot change
  private record FinishIssue( String message, boolean fixedConflict )
  {
  }

  // dependency and capacity connections that must stay together during speculative replays
  private static final class LeadComponent
  {
    private final List<TaskState>                m_tasks            = new ArrayList<>();       // captured tasks in dependency order
    private final List<NamedResource>            m_resources        = new ArrayList<>();       // physical resources in plan order
    private final List<TaskState>                m_leads            = new ArrayList<>();       // successors to verify after each trial
    private final List<TaskState>                m_deferredFinishes = new ArrayList<>();       // finish constraints to verify after each trial
    private final List<Map<Integer, DateTime>>   m_profiles         = new ArrayList<>();       // candidate dates in discovery order
    private final List<Map<Integer, DateTime>>   m_lateProfiles     = new ArrayList<>();       // candidates that avoid earlier overlap
    private final Set<Map<Integer, DateTime>>    m_triedProfiles    = new LinkedHashSet<>();   // profiles already replayed from either list
    private final Map<Task, LeadIssue>           m_issues           = new IdentityHashMap<>(); // diagnostic evidence for fallback leads
    private final Map<Task, FinishIssue>         m_finishIssues     = new IdentityHashMap<>(); // reasons speculative bookings were withheld
    private final Set<ReplayCandidate>           m_triedReplays     = new HashSet<>();         // date and booking combinations already run
    private final LinkedHashSet<ReplayCandidate> m_bookingRetries   = new LinkedHashSet<>();   // retries with failed bookings withheld
    private final Set<Integer>                   m_bookings         = new LinkedHashSet<>();   // all deferred task rows in the component
    private int                                  m_nextProfile;                                // next candidate in discovery order
    private int                                  m_nextLateProfile;                            // next candidate without deliberate overlap
    private int                                  m_verifiedStarts;                             // largest verified number of starts
    private VerifiedReplay                       m_selected;                                   // best verified dates and allocations

    /************************************ verifiedBookingCount ************************************/
    private int verifiedBookingCount()
    {
      // count the deferred bookings verified together by the selected replay
      return m_selected == null ? 0 : m_selected.candidate().bookings().size();
    }

    /**************************************** nextProfile *****************************************/
    private Map<Integer, DateTime> nextProfile()
    {
      // try overlap first and reserve the final slot for a distinct late candidate
      while ( m_triedProfiles.size() < MAX_LEAD_TRIALS )
      {
        boolean hasLate = m_nextLateProfile < m_lateProfiles.size();
        Map<Integer, DateTime> profile;
        if ( m_nextProfile < m_profiles.size() && ( !hasLate || m_triedProfiles.size() < MAX_LEAD_TRIALS - 1 ) )
          profile = m_profiles.get( m_nextProfile++ );
        else if ( hasLate )
          profile = m_lateProfiles.get( m_nextLateProfile++ );
        else
          return null;

        if ( m_triedProfiles.add( profile ) )
          return profile;
      }
      return null;
    }
  }

  // captured settings and requests for one physical resource
  private record NamedResource( Resource resource, Calendar calendar, long start, long end, int capacity100,
      List<NamedAssignment> assignments, WorkingGaps gaps )
  {
    /*************************************** productiveEnd ****************************************/
    private long productiveEnd( DateTime normalFinish )
    {
      // bound possible work by availability and any known normal finish
      return normalFinish == null ? end : Math.min( normalFinish.toSerialMilliseconds(), end );
    }
  }

  // compiled gap lookup shared by physical resources with the same effective calendar
  private static final class WorkingGaps
  {
    private final Calendar  m_calendar;             // effective calendar throughout this synchronous run
    private CalendarWindows m_windows;              // compiled only if a row might bridge a gap
    private long            m_end = Long.MIN_VALUE; // common end of the current batch of gap checks
    private long            m_workingFrom;          // latest lower bound known to include working time
    private long            m_closedFrom;           // earliest lower bound known to be wholly closed

    /**************************************** constructor ****************************************/
    WorkingGaps( Calendar calendar )
    {
      // reuse one compiled traversal for the effective calendar
      m_calendar = calendar;
    }

    /***************************************** isClosed ******************************************/
    boolean isClosed( long from, long to )
    {
      // for one end, work proven in a window also exists in every wider window
      if ( to != m_end )
      {
        m_end = to;
        m_workingFrom = Long.MIN_VALUE;
        m_closedFrom = to;
      }
      if ( from <= m_workingFrom )
        return false;
      if ( from >= m_closedFrom )
        return true;

      if ( m_windows == null )
        m_windows = new CalendarWindows( m_calendar );
      long working = m_windows.firstWorkingInstant( from, to );
      if ( working < to )
      {
        m_workingFrom = working;
        return false;
      }
      m_closedFrom = from;
      return true;
    }
  }

  // prepared time or exact resource-day target, including a positive input with an empty calendar basis
  private record FixedWorkTarget( long millis, ExactFraction dayHundredths, boolean emptyBasis )
  {
  }

  // project calendar conversion factors shared by all fixed-work targets in a run
  private static final class CalendarWorkUnits
  {
    private final Calendar m_calendar;         // captured project calendar
    private final DateTime m_start;            // captured project start for the reference year
    private long           m_cycleWeight = -1; // cycle weight in hundredths, or unset
    private long           m_yearWeight  = -1; // reference-year weight in hundredths, or unset
    private int            m_visits;           // preflight work spent building the factors

    /***************************************** constructor *****************************************/
    private CalendarWorkUnits( Calendar calendar, DateTime start )
    {
      // capture the project inputs used to size calendar-based work
      m_calendar = calendar;
      m_start = start;
    }

    /***************************************** dayHundredths ***************************************/
    private ExactFraction dayHundredths( TimeSpan work )
    {
      // keep fractional calendar targets exact in the resource-day clock's units
      long quantity = work.getQuantity();
      if ( quantity == 0 )
        return ExactFraction.ZERO;

      if ( work.getUnit() == Unit.WEEKS )
      {
        var cycle = m_calendar.getNormals();
        if ( m_cycleWeight < 0 )
        {
          // average the whole repeating cycle without dated exceptions
          m_cycleWeight = 0;
          for ( DayType day : cycle )
            if ( day.hasWorkingTime() )
              m_cycleWeight += day.getEquivalentDayHundredths();
          m_visits += cycle.size();
        }
        return ExactFraction.of( quantity * 7 * m_cycleWeight, 100L * cycle.size() );
      }

      if ( m_yearWeight < 0 )
      {
        // count full dates from the represented project start to its clamped anniversary
        long first = Math.floorDiv( m_start.toSerialMilliseconds(), Time.MILLIS_PER_DAY );
        long end = LocalDate.ofEpochDay( first ).plusYears( 1 ).toEpochDay();
        var cycle = m_calendar.getNormals();
        m_yearWeight = 0;
        for ( long date = first; date < end; date++ )
        {
          // beyond the stored date range only the repeating cycle can contribute
          DayType day = date <= Date.MAX_VALUE.getEpochDay() ? m_calendar.getDayType( Date.ofEpochDay( date ) )
              : cycle.get( Math.floorMod( date - m_calendar.getAnchor().getEpochDay(), cycle.size() ) );
          if ( day.hasWorkingTime() )
            m_yearWeight += day.getEquivalentDayHundredths();
        }
        m_visits += (int) ( end - first );
      }
      return ExactFraction.of( quantity * m_yearWeight, work.getUnit() == Unit.MONTHS ? 1200 : 100 );
    }
  }

  // capacity and current interval for one task-resource pair
  private static final class NamedAssignment
  {
    private final TaskState  m_task;                                 // task borrowing capacity from this resource
    private final int        m_cap100;                               // assignment maximum in hundredths
    private int              m_allocation100;                        // current or held quantity in hundredths
    private int              m_row             = -1;                 // most recent interval in the builder
    private long             m_end;                                  // exclusive end of the most recent interval
    private double           m_rowQuantity;                          // occupied quantity in the most recent interval
    private ExactFraction    m_exactAllocation = ExactFraction.ZERO; // current or held grant on the fractional timeline
    private ExactFraction    m_rowGrant;                             // precise grant in the most recent interval
    private int              m_groupIndex;                           // index of this pair in the task's coordinated requests
    private int              m_dayWeight;                            // equivalent-day weight in hundredths for the row
    private int              m_dayMillis;                            // working milliseconds used to accrue day credit in the row
    private boolean          m_held;                                 // most recent interval occupies capacity through rounding
    private boolean          m_clipped;                              // most recent interval is an isolated final millisecond
    private final WorkTotal  m_credit          = new WorkTotal();    // accumulated credits in the most recent interval
    private TimelineResource m_timelineResource;                     // owning resource on the shared timeline
    private long             m_protectedStart  = Long.MIN_VALUE;     // first productive instant protected during SS activation

    /*************************************** constructor *****************************************/
    private NamedAssignment( TaskState task, int cap )
    {
      // capture the requesting task and this resource's independent quantity cap
      m_task = task;
      m_cap100 = cap;
    }

    /***************************************** hasGrant ********************************************/
    private boolean hasGrant()
    {
      // the shared timeline uses either native hundredths or an exact fractional grant
      return m_allocation100 > 0 || !m_exactAllocation.isZero();
    }

    /**************************************** canWorkOn ********************************************/
    private boolean canWorkOn( DayType day )
    {
      // a day target can only use working time that earns equivalent-day credit
      return day != null && ( !m_task.usesResourceDays() || day.getEquivalentDayHundredths() > 0 );
    }

    /***************************************** recordWork *****************************************/
    private void recordWork( AllocationStore.Builder builder, NamedResource resource, DayType day, long start, long end,
        boolean clipped )
    {
      // record whole milliseconds at the full grant and isolate a partly productive final millisecond
      boolean exact = !m_exactAllocation.isZero();
      double quantity = exact ? m_exactAllocation.doubleValue() : m_allocation100 / 100.0;
      long wholeEnd = clipped ? end - 1 : end;
      if ( start < wholeEnd )
      {
        long elapsed = wholeEnd - start;
        double workMillis = exact ? m_exactAllocation.multiply( elapsed ).doubleValue()
            : (double) elapsed * m_allocation100 / 100.0;
        recordCredit( builder, resource, start, wholeEnd, workMillis, day, false, false, quantity );
      }
      if ( clipped )
        recordCredit( builder, resource, wholeEnd, end, finalWorkCredit( exact ), day, false, true, quantity );
    }

    /*************************************** finalWorkCredit **************************************/
    private double finalWorkCredit( boolean exact )
    {
      // use the completion clock's fractional credit and keep exact grants through multiplication
      if ( m_task.m_exactWorkTarget != null )
      {
        ExactFraction grant = exact ? m_exactAllocation : ExactFraction.of( m_allocation100, 100 );
        return grant.multiply( m_task.m_exactUpdate.finalFraction() ).doubleValue();
      }
      if ( m_task.m_workTarget != null )
        return m_task.m_finalWorkFraction.credit( m_allocation100 );

      return exact ? m_exactAllocation.doubleValue() * m_task.m_finishFraction
          : m_task.m_finishFraction * m_allocation100 / 100.0;
    }

    /***************************************** recordHold *****************************************/
    private void recordHold( AllocationStore.Builder builder, NamedResource resource, DayType day, long start,
        long end )
    {
      // keep the last grant occupied through rounding with zero work credit
      double quantity = m_exactAllocation.isZero() ? m_allocation100 / 100.0 : m_exactAllocation.doubleValue();
      recordCredit( builder, resource, start, end, 0.0, day, true, false, quantity );
    }

    /**************************************** recordCredit ****************************************/
    private void recordCredit( AllocationStore.Builder builder, NamedResource resource, long start, long end,
        double workMillis, DayType day, boolean held, boolean clipped, double quantity )
    {
      // extend only like measurements, keeping clipped work isolated on both sides
      int weight = held ? 0 : day.getEquivalentDayHundredths();
      int dayMillis = day.getWorkingMillis();
      double workDays = workMillis / dayMillis * ( weight / 100.0 );
      WorkingGaps gaps = resource.gaps();
      if ( m_row >= 0 && m_rowQuantity == quantity && m_held == held && !m_clipped && !clipped
          && (long) m_dayWeight * dayMillis == (long) weight * m_dayMillis
          && m_exactAllocation.hasSameValue( m_rowGrant )
          && ( m_end == start || m_end < start && gaps.isClosed( m_end, start ) ) )
      {
        m_credit.add( workMillis, workDays );
        builder.updateProgress( m_row, end, m_credit.getMillis(), m_credit.getDays() );
      }
      else
      {
        m_credit.reset( workMillis, workDays );
        m_row = builder.addInterval( m_task.m_task, resource.resource(), start, end, quantity, workMillis, workDays );
        m_rowQuantity = quantity;
        m_rowGrant = m_exactAllocation;
        m_dayWeight = weight;
        m_dayMillis = dayMillis;
        m_held = held;
        m_clipped = clipped;
      }
      m_end = end;
    }
  }

  // changes to a task's claim on a resource at a scheduling boundary
  private enum ResourceChange
  {
    START, HOLD, RELEASE, CUTOFF
  }

  // resource timeline boundary shared by all events at the same instant
  private record ResourceEvent( long instant, NamedAssignment assignment, ResourceChange change )
  {
  }

  // ordered changes to task and resource state at one instant
  private enum TimelineChange
  {
    STOP_WORK, FINISH, START
  }

  // a task boundary on the shared timeline
  private record TimelineEvent( long instant, TimelineChange change, TaskState task )
  {
  }

  // capacity requests and the current availability segment for a physical resource
  private final class TimelineResource
  {
    private final NamedResource        m_resource;                                         // validated resource settings
    private final Set<NamedAssignment> m_working      = new TreeSet<>( ASSIGNMENT_ORDER ); // contenders in priority order
    private final Set<NamedAssignment> m_held         = new TreeSet<>( ASSIGNMENT_ORDER ); // allocations retained through end rounding
    private DayType                    m_workingDay;                                       // productive day type, or null outside working time
    private long                       m_dayStart     = Long.MIN_VALUE;                    // midnight of the cached calendar date
    private DayType                    m_day;                                              // day type for the cached calendar date
    private ExactFraction              m_exactRemaining;                                   // residual capacity in the fractional timeline
    private long                       m_nextBoundary = Long.MIN_VALUE;                    // end of the current availability segment

    /***************************************** constructor *****************************************/
    private TimelineResource( NamedResource resource )
    {
      // retain the calendar, availability and capacity for this resource
      m_resource = resource;
    }

    /************************************** updateAvailability *************************************/
    private void updateAvailability( long instant )
    {
      // reuse the current segment until a period, date or availability boundary changes it
      if ( instant < m_nextBoundary )
        return;
      m_workingDay = null;
      if ( instant < m_resource.start() )
      {
        m_nextBoundary = m_resource.start();
        return;
      }
      if ( instant >= m_resource.end() )
      {
        m_nextBoundary = Long.MAX_VALUE;
        return;
      }

      DateTime position = DateTime.ofSerialMilliseconds( instant );
      long midnight = (long) position.getEpochDay() * Time.MILLIS_PER_DAY;
      m_nextBoundary = Math.min( midnight + Time.MILLIS_PER_DAY, m_resource.end() );
      // charge automatic runs once per resource calendar date, including days with no working periods
      if ( m_dayStart != midnight )
      {
        Date date = position.getDate();
        m_day = m_countCalendarWork || !m_leadSuccessors.isEmpty() || !m_deferredFinishTasks.isEmpty()
            ? visitCalendarDate( m_resource.calendar(), date )
            : m_resource.calendar().getDayType( date );
        m_dayStart = midnight;
      }
      for ( WorkPeriod period : m_day.getWorkPeriods() )
      {
        long start = midnight + period.getStart().toMillisecondsOfDay();
        if ( instant < start )
        {
          m_nextBoundary = Math.min( m_nextBoundary, start );
          break;
        }
        long end = midnight + period.getEnd().toMillisecondsOfDay();
        if ( instant < end )
        {
          m_workingDay = m_day;
          m_nextBoundary = Math.min( m_nextBoundary, end );
          break;
        }
      }
    }

    /**************************************** recordInterval ***************************************/
    private void recordInterval( AllocationStore.Builder builder, long start, long end )
    {
      // record rounding holds before productive grants for the current working day
      DayType day = m_workingDay;
      if ( day == null )
        return;

      for ( NamedAssignment assignment : m_held )
        assignment.recordHold( builder, m_resource, day, start, end );

      for ( NamedAssignment assignment : m_working )
        if ( assignment.hasGrant() )
          assignment.recordWork( builder, m_resource, day, start, end, assignment.m_task.isClippedFinish( end ) );
    }

    /****************************************** allocate *******************************************/
    private void allocate( long instant )
    {
      // honour rounding holds and first-millisecond grants before ranking other contenders
      int remaining = m_resource.capacity100();
      for ( NamedAssignment assignment : m_held )
        remaining -= Math.min( remaining, assignment.m_allocation100 );
      for ( NamedAssignment assignment : m_working )
        if ( assignment.m_protectedStart == instant )
          remaining -= Math.min( remaining, assignment.m_allocation100 );

      for ( NamedAssignment assignment : m_working )
        if ( assignment.m_protectedStart != instant )
        {
          assignment.m_allocation100 = assignment.canWorkOn( m_workingDay ) ? Math.min( remaining, assignment.m_cap100 )
              : 0;
          remaining -= assignment.m_allocation100;
        }
    }
  }

  // bounded scheduler for plans whose task dates depend on shared resource capacity
  private final class SharedTimeline
  {
    private final DateTime                     m_limit;                                            // admitted calculation horizon
    private final long                         m_lastInstant;                                      // horizon in serial milliseconds
    private final AllocationStore.Builder      m_builder;                                          // committed allocation intervals, or null without resources
    private final PriorityQueue<TimelineEvent> m_events            = new PriorityQueue<>(
        Comparator.comparingLong( TimelineEvent::instant ).thenComparing( TimelineEvent::change )
            .thenComparing( TimelineEvent::task, STATE_ORDER ) );                                  // task events ordered by instant and phase
    private final Set<TimelineResource>        m_active            = new LinkedHashSet<>();        // resources with work or holds
    private final Set<TaskState>               m_provisionalStarts = new LinkedHashSet<>();        // starts that rely on this interval committing
    private final List<TaskState>              m_workingTargets    = new ArrayList<>();            // fixed-work tasks with capacity in this interval
    private final Set<TaskState>               m_startingTargets   = new LinkedHashSet<>();        // work tasks granted capacity in the current wave
    private final Set<TaskState>               m_unlockingTargets  = new LinkedHashSet<>();        // grants needed by newly eligible SS successors
    private final Set<TaskState>               m_trialSuccessors   = new LinkedHashSet<>();        // successors to check against the current grants
    private final Set<TaskState>               m_exactEligible     = new TreeSet<>( STATE_ORDER ); // contenders for fractional grants

    /***************************************** constructor *****************************************/
    private SharedTimeline( DateTime limit )
    {
      // bind requests and count the predecessor signals that gate a successor's start
      m_limit = limit;
      m_lastInstant = limit.toSerialMilliseconds();
      m_builder = m_namedResources.isEmpty() ? null : createAllocationBuilder();

      // traverse physical resources in plan order while retaining each pair's resolved request index
      for ( TaskState state : m_orderedTasks )
        if ( state.m_timelineAssignments != null )
          state.m_timelineAssignments.clear();
      for ( NamedResource named : m_namedResources )
      {
        var resource = new TimelineResource( named );
        for ( NamedAssignment assignment : named.assignments() )
        {
          assignment.m_timelineResource = resource;
          assignment.m_task.m_timelineAssignments.add( assignment );
        }
      }

      for ( TaskState state : m_orderedTasks )
        if ( !state.m_earlyStart && state.m_predecessors != null )
          for ( Dependency dependency : state.m_predecessors )
          {
            // leads and finish constraints can allow work before the source event
            if ( dependency.lag100ths < 0 || !dependency.type.constrainsSuccessorStart() )
              continue;
            TaskState predecessor = m_statesByTask.get( dependency.task );
            if ( dependency.type.usesPredecessorStart() )
            {
              if ( predecessor.m_startSuccessors == null )
                predecessor.m_startSuccessors = new ArrayList<>();
              predecessor.m_startSuccessors.add( state );
            }
            else
            {
              if ( predecessor.m_finishSuccessors == null )
                predecessor.m_finishSuccessors = new ArrayList<>();
              predecessor.m_finishSuccessors.add( state );
            }
            state.m_incoming++;
          }
    }

    /***************************************** calculate *******************************************/
    private AllocationStore calculate()
    {
      // validate the required independent dates before queuing any work
      if ( m_hasEarlyBoundaries )
        for ( TaskState state : m_orderedTasks )
          if ( state.m_earlyStart )
          {
            // a fallback can signal the fixed start without booking or signalling an unverified finish
            boolean withholdFinish = state.m_deferredFinishLinks != null
                && !m_trialBookings.contains( state.m_taskNumber );
            calculateTaskTiming( state, m_limit, !state.m_earlyFinish || withholdFinish );
            if ( withholdFinish && state.m_startValidated )
            {
              state.m_failure = new TaskFailure(
                  "Task " + state.m_taskNumber + ": Could not verify the finish for link "
                      + dependencyLinkText( state.m_deferredFinishLinks.getFirst() ) + ". Check the linked tasks." );
              setTiming( state, state.m_enteredStart, state.m_enteredFinish, null );
            }
          }

      // advance only between changes to task timing or available resource capacity
      for ( TaskState state : m_orderedTasks )
        if ( state.m_incoming == 0 )
          queueStart( state, false );

      long instant = m_events.isEmpty() ? m_lastInstant : m_events.peek().instant();
      try
      {
        while ( true )
        {
          processEvents( instant, false );
          if ( instant == m_lastInstant || m_events.isEmpty() && m_active.isEmpty() )
            break;

          long next = allocate( instant );
          next = findIntervalEnd( instant, next );
          commitInterval( instant, next );
          m_provisionalStarts.clear();
          instant = next;
        }
      }
      catch ( TaskFailure failure )
      {
        // no part of a refused interval is published, including starts that relied on its work
        for ( TaskState state : m_provisionalStarts )
        {
          state.m_startValidated = false;
          state.m_timing = null;
          state.m_failure = null;
          state.m_workEnd = null;
          state.m_measuredResources = 0;
        }
      }

      for ( TaskState state : m_orderedTasks )
        finishPendingTask( state, instant );
      return m_builder == null ? AllocationStore.empty() : m_builder.build();
    }

    /**************************************** queueStart *******************************************/
    private void queueStart( TaskState state, boolean provisional )
    {
      // reuse independently validated starts or check the remaining bounds once their signals arrive
      if ( state.m_earlyStart && !state.m_startValidated )
        return;
      try
      {
        state.m_candidateStart = state.m_earlyStart ? state.m_timing.getStart() : calculateTaskStart( state, m_limit );
        if ( state.m_candidateStart.toSerialMilliseconds() > m_lastInstant )
          throw new TaskFailure(
              "Task " + state.m_taskNumber + ": Start is after the scheduling limit of " + warningDate( m_limit ) + ".",
              FailureKind.HORIZON );
        m_events.add( new TimelineEvent( state.m_candidateStart.toSerialMilliseconds(), TimelineChange.START, state ) );
      }
      catch ( TaskFailure failure )
      {
        if ( provisional )
          m_provisionalStarts.add( state );
        state.m_failure = failure;
        setTiming( state, state.m_enteredStart, state.m_enteredFinish, null );
      }
      catch ( ArithmeticException failure )
      {
        if ( provisional )
          m_provisionalStarts.add( state );
        state.m_failure = new TaskFailure(
            "Task " + state.m_taskNumber + ": Date is out of range. Check the dates and duration.", failure );
        setTiming( state, state.m_enteredStart, state.m_enteredFinish, null );
      }
    }

    /*************************************** processEvents ****************************************/
    private void processEvents( long instant, boolean provisional )
    {
      // apply due task events before allocating capacity at this instant
      while ( !m_events.isEmpty() && m_events.peek().instant() == instant )
      {
        TimelineEvent event = m_events.remove();
        TaskState state = event.task();
        switch ( event.change() )
        {
          case STOP_WORK -> stopWork( state, instant );
          case FINISH -> {
            if ( state.m_timelineAssignments != null )
              for ( NamedAssignment assignment : state.m_timelineAssignments )
              {
                TimelineResource resource = assignment.m_timelineResource;
                resource.m_held.remove( assignment );
                if ( resource.m_working.isEmpty() && resource.m_held.isEmpty() )
                  m_active.remove( resource );
              }
            releaseSuccessors( state.m_finishSuccessors, provisional );
          }
          case START -> activateTask( state, provisional );
        }
      }
    }

    /**************************************** activateTask *****************************************/
    private void activateTask( TaskState state, boolean provisional )
    {
      // positive ASAP work joins contention before its start can be validated
      if ( provisional )
        m_provisionalStarts.add( state );
      var finishIssue = m_summaryProfile == null ? null : m_summaryProfile.m_finishBlocked.get( state.m_task );
      if ( finishIssue != null )
      {
        state.m_failure = new SummaryBlockFailure( finishIssue );
        // the entered start can supply SS even though the finish has not validated
        state.m_startValidated = state.m_enteredStart != null;
        setTiming( state, state.m_enteredStart, state.m_enteredFinish, null );
        if ( state.m_startValidated )
          releaseSuccessors( state.m_startSuccessors, provisional );
        return;
      }
      if ( state.hasPositiveWorkTarget() )
      {
        if ( state.m_fixedWork.emptyBasis() || state.m_timelineAssignments == null )
        {
          // explain why the work target cannot be met without completing the task as a milestone
          String reason;
          if ( state.m_task.getValue( Task.FIELD.Resources.ordinal() ) == null )
            reason = "No resource is assigned for the required work.";
          else if ( state.m_fixedWork.emptyBasis() )
            reason = "No working days for this Work value. Check the project calendar or enter Work in hours.";
          else
            reason = "Assigned resources have no capacity for this work. Check assignment amounts and availability.";
          state.m_failure = new TaskFailure( "Task " + state.m_taskNumber + ": " + reason );
          if ( state.m_enteredStart != null )
            confirmStart( state, state.m_enteredStart, provisional );
          else
            setTiming( state, null, null, null );
          return;
        }

        if ( state.usesResourceDays() )
          state.m_exactWorkTarget = new IntervalProgress.ExactWorkTarget( state.m_fixedWork.dayHundredths() );
        else if ( m_needsCoordinatedAllocation )
          state.m_exactWorkTarget = new IntervalProgress.ExactWorkTarget( state.m_fixedWork.millis() );
        else
          state.m_workTarget = new IntervalProgress.WorkTarget( state.m_fixedWork.millis() );
        if ( state.m_enteredStart != null )
          confirmStart( state, state.m_enteredStart, provisional );
        startWork( state );
        return;
      }

      DateTime normalFinish;
      if ( state.m_earlyFinish )
      {
        // publish the ordinary signals at their events and let rounded finish release held capacity
        normalFinish = state.m_timing.getEnd();
        releaseSuccessors( state.m_startSuccessors, provisional );
        DateTime finish = state.m_timing.getRoundedEnd();
        if ( finish != null )
          m_events.add( new TimelineEvent( finish.toSerialMilliseconds(), TimelineChange.FINISH, state ) );
      }
      else
      {
        DateTime start = state.m_candidateStart;
        confirmStart( state, start, provisional );
        normalFinish = state.m_enteredFinish;
        try
        {
          normalFinish = calculateNormalFinish( state, start, m_limit );
          state.m_workEnd = normalFinish;
          completeTask( state, normalFinish );
        }
        catch ( DurationCutoff failure )
        {
          state.m_workEnd = m_limit;
          state.m_failure = failure;
          setTiming( state, start, normalFinish, null );
        }
        catch ( TaskFailure failure )
        {
          state.m_failure = failure;
          setTiming( state, start, normalFinish, null );
        }
        catch ( ArithmeticException failure )
        {
          state.m_failure = new TaskFailure(
              "Task " + state.m_taskNumber + ": Date is out of range. Check the dates and duration.", failure );
          setTiming( state, start, normalFinish, null );
        }
      }

      if ( state.m_workEnd != null
          && state.m_workEnd.toSerialMilliseconds() > state.m_candidateStart.toSerialMilliseconds() )
      {
        startWork( state );
        // a cutoff with an unknown finish leaves the productive window incomplete
        if ( normalFinish != null )
          m_events.add( new TimelineEvent( normalFinish.toSerialMilliseconds(), TimelineChange.STOP_WORK, state ) );
      }
      else if ( state.m_workEnd != null && normalFinish != null )
        state.m_measuredResources = state.m_resourceSearches;
    }

    /**************************************** confirmStart *****************************************/
    private void confirmStart( TaskState state, DateTime start, boolean provisional )
    {
      // make the validated start available to SS successors
      state.m_startValidated = true;
      setTiming( state, start, null, null );
      releaseSuccessors( state.m_startSuccessors, provisional );
    }

    /************************************* releaseSuccessors ***************************************/
    private void releaseSuccessors( List<TaskState> successors, boolean provisional )
    {
      // admit successors as soon as every required predecessor boundary becomes available
      if ( successors != null )
        for ( TaskState successor : successors )
          if ( --successor.m_incoming == 0 )
            queueStart( successor, provisional );
    }

    /***************************************** startWork ******************************************/
    private void startWork( TaskState state )
    {
      // include the task in contention on each of its assigned resources
      if ( state.m_timelineAssignments != null )
        for ( NamedAssignment assignment : state.m_timelineAssignments )
        {
          TimelineResource resource = assignment.m_timelineResource;
          resource.m_working.add( assignment );
          m_active.add( resource );
        }
    }

    /****************************************** stopWork ******************************************/
    private void stopWork( TaskState state, long instant )
    {
      // preserve the preceding allocation through end rounding when the task held capacity
      state.m_measuredResources = state.m_resourceSearches;
      if ( state.m_timelineAssignments != null )
        for ( NamedAssignment assignment : state.m_timelineAssignments )
        {
          TimelineResource resource = assignment.m_timelineResource;
          resource.m_working.remove( assignment );
          DateTime finish = state.m_timing.getRoundedEnd();
          if ( assignment.hasGrant() && ( finish == null || finish.toSerialMilliseconds() > instant ) )
            resource.m_held.add( assignment );
          if ( resource.m_working.isEmpty() && resource.m_held.isEmpty() )
            m_active.remove( resource );
        }
    }

    /**************************************** completeTask ****************************************/
    private void completeTask( TaskState state, DateTime normalFinish )
    {
      // retain normal completion and queue release only if rounded completion validates
      DateTime finish = null;
      try
      {
        finish = calculateRoundedFinish( state, normalFinish, m_limit );
        m_events.add( new TimelineEvent( finish.toSerialMilliseconds(), TimelineChange.FINISH, state ) );
      }
      catch ( TaskFailure failure )
      {
        state.m_failure = failure;
      }
      catch ( ArithmeticException failure )
      {
        state.m_failure = new TaskFailure(
            "Task " + state.m_taskNumber + ": Date is out of range. Check the dates and duration.", failure );
      }
      setTiming( state, state.m_timing.getStart(), normalFinish, finish );
    }

    /****************************************** allocate *******************************************/
    private long allocate( long instant )
    {
      // confirm new ASAP work starts in waves as zero-lag SS successors join contention
      allocateResources( instant );

      long protectionEnd = m_lastInstant;
      while ( true )
      {
        // leave tentative starts private until any newly eligible successors have had their turn
        m_startingTargets.clear();
        for ( var resource : m_active )
          for ( NamedAssignment assignment : resource.m_working )
          {
            TaskState state = assignment.m_task;
            if ( state.hasWorkClock() && !state.m_startValidated && assignment.hasGrant() )
              m_startingTargets.add( state );
          }

        if ( m_startingTargets.isEmpty() )
          return protectionEnd;

        DateTime now = DateTime.ofSerialMilliseconds( instant );
        findUnlockingStarts( now );
        if ( m_unlockingTargets.isEmpty() )
        {
          confirmGrantedStarts( m_startingTargets, now );
          return protectionEnd;
        }

        // protect only grants that establish starts needed by successors entering this wave
        for ( TaskState state : m_unlockingTargets )
          if ( m_needsCoordinatedAllocation )
            state.m_protectedGrant = instant;
          else
            for ( NamedAssignment assignment : state.m_timelineAssignments )
              if ( assignment.m_allocation100 > 0 )
                assignment.m_protectedStart = instant;
        confirmGrantedStarts( m_unlockingTargets, now );

        protectionEnd = instant + 1;
        processEvents( instant, true );
        allocateResources( instant );
      }
    }

    /*************************************** allocateResources ************************************/
    private void allocateResources( long instant )
    {
      // retain the resource-by-resource path when every request has an independent hundredths cap
      if ( !m_needsCoordinatedAllocation )
      {
        for ( var resource : m_active )
        {
          resource.updateAvailability( instant );
          resource.allocate( instant );
        }
        return;
      }

      allocateCoordinatedCapacity( m_active, m_exactEligible, instant );
    }

    /************************************** findUnlockingStarts ***********************************/
    private void findUnlockingStarts( DateTime now )
    {
      // test grants together so a successor waiting on several starts can enter the same wave
      m_unlockingTargets.clear();
      m_trialSuccessors.clear();
      for ( TaskState state : m_startingTargets )
        if ( state.m_startSuccessors != null )
          m_trialSuccessors.addAll( state.m_startSuccessors );

      long instant = now.toSerialMilliseconds();
      for ( TaskState successor : m_trialSuccessors )
      {
        try
        {
          if ( calculateTaskStart( successor, now, m_startingTargets ).toSerialMilliseconds() != instant )
            continue;
        }
        catch ( TaskFailure | ArithmeticException failure )
        {
          // still missing a bound, starts later, or has a conflict handled when its real bounds are known
          continue;
        }

        for ( Dependency dependency : successor.m_predecessors )
        {
          TaskState predecessor = m_statesByTask.get( dependency.task );
          // a lead never unlocks a timeline event through a provisional resource grant
          if ( dependency.type.usesPredecessorStart() && dependency.lag100ths >= 0
              && m_startingTargets.contains( predecessor ) )
            m_unlockingTargets.add( predecessor );
        }
      }
    }

    /************************************* confirmGrantedStarts ***********************************/
    private void confirmGrantedStarts( Set<TaskState> states, DateTime now )
    {
      // publish granted starts provisionally until their first productive interval is admitted
      long instant = now.toSerialMilliseconds();
      for ( TaskState state : states )
      {
        m_provisionalStarts.add( state );
        DateTime start = state.m_candidateStart.toSerialMilliseconds() == instant ? state.m_candidateStart : now;
        confirmStart( state, start, true );
      }
    }

    /*************************************** findIntervalEnd **************************************/
    private long findIntervalEnd( long instant, long next )
    {
      // stop at the earliest external change or fixed-work completion on any resource
      if ( !m_events.isEmpty() )
        next = Math.min( next, m_events.peek().instant() );
      for ( var resource : m_active )
        next = Math.min( next, resource.m_nextBoundary );

      // sum the physical grants once in the selected clock's native units
      for ( var resource : m_active )
        if ( resource.m_workingDay != null )
          for ( NamedAssignment assignment : resource.m_working )
            if ( assignment.m_task.hasWorkClock() && assignment.hasGrant() )
            {
              TaskState state = assignment.m_task;
              if ( state.m_intervalRate100 == 0 && state.m_exactRate.isZero() )
                m_workingTargets.add( state );
              if ( state.m_exactWorkTarget == null )
                state.m_intervalRate100 += assignment.m_allocation100;
              else
              {
                ExactFraction rate = m_needsCoordinatedAllocation ? assignment.m_exactAllocation
                    : ExactFraction.of( assignment.m_allocation100, 100 );
                if ( state.usesResourceDays() )
                {
                  // express the grant in hundredths of a resource-day per working millisecond
                  DayType day = resource.m_workingDay;
                  rate.reserveWork( ExactFraction.ONE, m_workBudget::reserveIntervalWork );
                  rate = rate.multiply( day.getEquivalentDayHundredths() ).divide( day.getWorkingMillis() );
                }
                state.m_exactRate.reserveWork( rate, m_workBudget::reserveIntervalWork );
                state.m_exactRate = state.m_exactRate.add( rate );
              }
            }

      for ( TaskState state : m_workingTargets )
      {
        var completion = state.m_exactWorkTarget == null
            ? state.m_workTarget.findCompletion( next - instant, state.m_intervalRate100 )
            : state.m_exactWorkTarget.findCompletion( next - instant, state.m_exactRate,
                m_workBudget::reserveIntervalWork );
        state.m_completion = Long.MAX_VALUE;
        state.m_fractionalCompletion = false;
        if ( completion != null )
        {
          next = instant + completion.offsetMillis();
          state.m_completion = next;
          state.m_fractionalCompletion = completion.fractional();
        }
      }
      return next;
    }

    /**************************************** commitInterval **************************************/
    private void commitInterval( long start, long end )
    {
      // admit every resource's measurements before changing any credits or remaining targets
      int rows = 0;
      for ( var resource : m_active )
        if ( resource.m_workingDay != null )
        {
          rows += resource.m_held.size();
          for ( NamedAssignment assignment : resource.m_working )
            if ( assignment.hasGrant() )
              rows += assignment.m_task.isClippedFinish( end ) && end - start > 1 ? 2 : 1;
        }
      m_workBudget.reserveIntervalWork( rows );
      prepareExactInterval( start, end );

      // advance the target once, then use the same final productive fraction on every assignment
      for ( TaskState state : m_workingTargets )
      {
        if ( state.m_exactWorkTarget == null )
        {
          state.m_finalWorkFraction = state.m_workTarget.commitInterval( end - start, state.m_intervalRate100,
              state.isClippedFinish( end ) );
          state.m_intervalRate100 = 0;
        }
        else
        {
          state.m_exactWorkTarget.commitInterval( state.m_exactUpdate );
          state.m_exactRate = ExactFraction.ZERO;
        }
        if ( state.m_completion == end )
        {
          DateTime finish = DateTime.ofSerialMilliseconds( end );
          state.m_workEnd = finish;
          completeTask( state, finish );
          m_events.add( new TimelineEvent( end, TimelineChange.STOP_WORK, state ) );
        }
      }
      m_workingTargets.clear();

      for ( var resource : m_active )
        resource.recordInterval( m_builder, start, end );
    }

    /************************************** prepareExactInterval **********************************/
    private void prepareExactInterval( long start, long end )
    {
      // charge every clock and resource credit before publishing any work from this interval
      boolean clippedExactWork = false;
      for ( TaskState state : m_workingTargets )
        if ( state.m_exactWorkTarget != null )
        {
          boolean clipped = state.isClippedFinish( end );
          state.m_exactUpdate = state.m_exactWorkTarget.prepareInterval( end - start, state.m_exactRate, clipped,
              m_workBudget::reserveIntervalWork );
          clippedExactWork |= clipped;
        }

      if ( !m_needsCoordinatedAllocation && !clippedExactWork )
        return;

      for ( var resource : m_active )
        if ( resource.m_workingDay != null )
        {
          if ( m_needsCoordinatedAllocation )
            for ( NamedAssignment assignment : resource.m_held )
              assignment.m_exactAllocation.reserveWork( ExactFraction.ONE, m_workBudget::reserveIntervalWork );
          for ( NamedAssignment assignment : resource.m_working )
            if ( assignment.hasGrant() )
            {
              TaskState state = assignment.m_task;
              boolean clipped = state.m_exactWorkTarget != null && state.isClippedFinish( end );
              if ( m_needsCoordinatedAllocation )
              {
                ExactFraction fraction = clipped ? state.m_exactUpdate.finalFraction() : ExactFraction.ONE;
                assignment.m_exactAllocation.reserveWork( fraction, m_workBudget::reserveIntervalWork );
              }
              else if ( clipped )
                state.m_exactUpdate.finalFraction().reserveWork( ExactFraction.ONE, m_workBudget::reserveIntervalWork );
            }
        }
    }

    /*************************************** finishPendingTask ************************************/
    private void finishPendingTask( TaskState state, long instant )
    {
      // finalise work measurement and explain unfinished tasks without inventing boundaries
      if ( state.m_startValidated && state.m_workEnd != null && state.m_measuredResources < state.m_resourceSearches )
      {
        // availability can establish a complete measurement before the task's normal finish is reached
        long start = state.m_timing.getStart().toSerialMilliseconds();
        DateTime normalFinish = state.m_timing.getEnd();
        int measured = 0;
        for ( NamedAssignment assignment : state.m_timelineAssignments )
        {
          NamedResource resource = assignment.m_timelineResource.m_resource;
          long productiveEnd = resource.productiveEnd( normalFinish );
          if ( Math.max( start, resource.start() ) >= productiveEnd || instant >= productiveEnd )
            measured++;
        }
        state.m_measuredResources = measured;
      }

      if ( state.m_failure != null || state.m_timing != null && state.m_timing.getRoundedEnd() != null )
        return;

      try
      {
        if ( !state.m_startValidated && state.m_predecessors != null )
          calculateTaskStart( state, m_limit );
        boolean unfinishedWork = state.m_startValidated && state.hasPositiveWorkTarget();
        String missing = "Start wasn't reached";
        if ( state.m_startValidated )
          missing = unfinishedWork ? "Work was unfinished" : "Finish wasn't reached";
        long expired = lastAvailabilityEnd( state, instant );
        String reason = "Task " + state.m_taskNumber + ": " + missing;
        if ( expired != Long.MIN_VALUE )
        {
          // every possible allocation has been measured, so an empty result is known zero work
          state.m_measuredResources = state.m_resourceSearches;
          state.m_failure = new TaskFailure( "Task " + state.m_taskNumber + ": " + remainingWorkText( state )
              + " remains. Resource availability ended on " + DateTime.ofSerialMilliseconds( expired - 1 ).getDate()
              + ". Extend availability or change the assignment." );
        }
        else if ( m_workBudget.getStopReason() != null )
          state.m_failure = new TaskFailure( reason + ".\n" + m_workBudget.getStopReason() );
        else
        {
          String message = unfinishedWork && !DateTime.MAX_VALUE.equals( m_limit )
              ? reason + " at the scheduling limit of " + warningDate( m_limit ) + "."
              : completionLimitReason( reason, m_limit );
          state.m_failure = new TaskFailure( message, FailureKind.HORIZON );
        }
      }
      catch ( TaskFailure failure )
      {
        state.m_failure = failure;
      }
      catch ( ArithmeticException failure )
      {
        state.m_failure = new TaskFailure(
            "Task " + state.m_taskNumber + ": Date is out of range. Check the dates and duration.", failure );
      }
      DateTime start = state.m_startValidated ? state.m_timing.getStart() : state.m_enteredStart;
      setTiming( state, start, state.m_enteredFinish, null );
    }

    /************************************** remainingWorkText *************************************/
    private String remainingWorkText( TaskState state )
    {
      // report the same remaining effort tracked by the scheduler, in hours or resource-days
      boolean days = state.usesResourceDays();
      double remaining = state.m_workTarget == null
          ? state.m_exactWorkTarget.remainingWork().doubleValue() / ( days ? 100 : Time.MILLIS_PER_HOUR )
          : state.m_workTarget.remainingWork100() / ( 100.0 * Time.MILLIS_PER_HOUR );
      BigDecimal rounded = BigDecimal.valueOf( remaining ).setScale( 3, RoundingMode.HALF_UP ).stripTrailingZeros();
      String quantity = rounded.signum() == 0 ? "Less than 0.001" : rounded.toPlainString();
      String unit = days ? "resource-day" : "person-hour";
      return quantity + " " + unit + ( rounded.equals( BigDecimal.ONE ) ? "" : "s" );
    }

    /************************************* lastAvailabilityEnd ************************************/
    private long lastAvailabilityEnd( TaskState state, long instant )
    {
      // only report exhausted availability once every productive assignment has passed a finite end
      if ( !state.hasWorkClock() )
        return Long.MIN_VALUE;

      long latest = Long.MIN_VALUE;
      for ( NamedAssignment assignment : state.m_timelineAssignments )
      {
        long end = assignment.m_timelineResource.m_resource.end();
        if ( end > instant || end == DateTime.MAX_VALUE.toSerialMilliseconds() )
          return Long.MIN_VALUE;
        latest = Math.max( latest, end );
      }
      return latest;
    }
  }

  // admission fixes the horizon and the type of results the pass will produce
  final class AdmittedCalculation<T>
  {
    private final DateTime               m_limit;      // validated calculation horizon
    private final boolean                m_quantities; // stage quantities and allocation intervals
    private final Function<TaskState, T> m_stageTask;  // produces the requested result for each task

    /*************************************** constructor *****************************************/
    private AdmittedCalculation( DateTime limit, boolean quantities, Function<TaskState, T> stageTask )
    {
      // capture which results to calculate within the admitted horizon
      m_limit = limit;
      m_quantities = quantities;
      m_stageTask = stageTask;
    }

    /***************************************** calculate *****************************************/
    StagedResults<T> calculate()
    {
      // calculate admitted timings and stage the requested results once
      if ( m_admission != this )
        throw new IllegalStateException( "Date calculation is no longer admitted" );

      // consume admission before traversal so a failed pass cannot be retried with used task state
      m_admission = null;
      m_calculationStarted = true;

      // duration dates are independent of allocations; all reliable windows must be known before sharing capacity
      if ( m_hasFixedWork )
        m_allocations = m_leadSuccessors.isEmpty() && m_deferredFinishTasks.isEmpty()
            ? new SharedTimeline( m_limit ).calculate()
            : calculateResourceLeads( m_limit );
      else if ( m_quantities && !m_namedResources.isEmpty() )
      {
        for ( TaskState state : m_orderedTasks )
          calculateTaskTiming( state, m_limit );
        m_allocations = m_needsCoordinatedAllocation ? stageGroupAllocations() : stageAllocations();
      }

      // preserve task identity and retain independent results after expected failures
      var results = new IdentityHashMap<Task, T>( m_orderedTasks.size() );
      TaskFailure firstFailure = null;
      for ( TaskState state : m_orderedTasks )
      {
        if ( state.m_timing == null )
          calculateTaskTiming( state, m_limit );
        results.put( state.m_task, m_stageTask.apply( state ) );
        if ( firstFailure == null )
          firstFailure = state.m_failure;
      }
      return new StagedResults<>( Collections.unmodifiableMap( results ), firstFailure, m_allocations );
    }
  }

  // dependency links, captured inputs and staged timing for one task in this invocation
  private static class TaskState
  {
    private final Task                       m_task;                                // original task identity
    private final int                        m_taskNumber;                          // task number captured for this run
    private final int                        m_priority;                            // priority captured for this run
    private Dependency[]                     m_predecessors;                        // captured predecessor links in input order
    private List<Dependency>                 m_finishDependencies;                  // links that constrain this task's finish
    private List<Dependency>                 m_deferredFinishLinks;                 // finish links verified against the same replay's allocations
    private int                              m_incoming;                            // predecessors still awaiting graph processing
    private ArrayList<TaskState>             m_successors;                          // tasks released by graph processing
    private TimeSpan                         m_duration;                            // validated target for a duration task
    private DateTime                         m_candidateStart;                      // earliest start after validated shared-timeline bounds
    private TimeSpan                         m_rounding;                            // validated optional end rounding
    private DateTime                         m_enteredStart;                        // fixed start, or null for ASAP
    private DateTime                         m_enteredFinish;                       // fixed normal finish, or null for duration tasks
    private DateTime                         m_deadline;                            // warning deadline captured for quantity staging
    private GroupAssignmentAllocator         m_groupAllocator;                      // coordinates multiple requests from one task
    private int                              m_resourceSearches;                    // task-resource pairs with positive requests
    private int                              m_measuredResources;                   // assigned resource windows fully covered by the attempt
    private boolean                          m_hasAllocationRows;                   // measured allocation rows available for the task
    private ReservationWindow                m_reservationWindow;                   // dates-first work and hold eligible for allocation
    private DateTime                         m_workEnd;                             // productive boundary on the shared timeline
    private double                           m_finishFraction = 1.0;                // productive fraction of the final represented millisecond
    private boolean                          m_startValidated;                      // start satisfies this task's supported dependency bounds
    private boolean                          m_startIndependent;                    // start can be resolved before resource allocation
    private boolean                          m_finishIndependent;                   // rounded finish can be resolved before resource allocation
    private boolean                          m_earlyStart;                          // start must be validated before the shared timeline runs
    private boolean                          m_earlyFinish;                         // finish must also be validated before the shared timeline runs
    private List<Dependency>                 m_resourceLeads;                       // leads that need allocation-dependent predecessor dates
    private boolean                          m_pendingResourceLead;                 // fallback blocked this task before trying its lead
    private long                             m_durationMillis;                      // working-millisecond target, or -1 for another duration basis
    private TaskTiming                       m_timing;                              // staged dates, never applied by date calculation
    private TaskFailure                      m_failure;                             // expected calculation failure or unavailable required bound
    private FixedWorkTarget                  m_fixedWork;                           // prepared target, or null for other task types
    private IntervalProgress.WorkTarget      m_workTarget;                          // outstanding work on the hundredths timeline
    private IntervalProgress.ExactWorkTarget m_exactWorkTarget;                     // outstanding work on the fractional timeline
    private IntervalProgress.ExactWorkUpdate m_exactUpdate;                         // admitted clock update and final productive fraction
    private ExactFraction                    m_exactRate      = ExactFraction.ZERO; // combined rate for a fractional interval
    private long                             m_protectedGrant = Long.MIN_VALUE;     // instant the complete grant establishes a start
    private long                             m_intervalRate100;                     // combined allocation in hundredths for this interval
    private long                             m_completion;                          // predicted fixed-work finish, or Long.MAX_VALUE if none
    private boolean                          m_fractionalCompletion;                // predicted finish has a partly productive millisecond
    private IntervalProgress.WorkFraction    m_finalWorkFraction;                   // committed fraction for the last millisecond
    private List<NamedAssignment>            m_timelineAssignments;                 // physical pairs on either coordinated allocation path
    private List<TaskState>                  m_startSuccessors;                     // successors waiting for this task's validated start
    private List<TaskState>                  m_finishSuccessors;                    // successors waiting for this task's validated rounded finish

    /*************************************** constructor *****************************************/
    private TaskState( Task task, int index )
    {
      // capture task identity, list position and priority for one dependency-ordering pass
      m_task = task;
      m_taskNumber = index;
      m_priority = task.getPriority();
    }

    /*************************************** constructor *****************************************/
    private TaskState( TaskState source )
    {
      // copy the prepared inputs without inheriting clocks, grants or validated dates from the fallback
      m_task = source.m_task;
      m_taskNumber = source.m_taskNumber;
      m_priority = source.m_priority;
      m_predecessors = source.m_predecessors;
      m_finishDependencies = source.m_finishDependencies;
      m_deferredFinishLinks = source.m_deferredFinishLinks;
      m_duration = source.m_duration;
      m_rounding = source.m_rounding;
      m_enteredStart = source.m_enteredStart;
      m_enteredFinish = source.m_enteredFinish;
      m_deadline = source.m_deadline;
      if ( source.m_groupAllocator != null )
        m_groupAllocator = new GroupAssignmentAllocator( source.m_groupAllocator );
      m_resourceSearches = source.m_resourceSearches;

      // retain independent leads as ordinary bounds while trial starts stand in for allocation-dependent leads
      m_startIndependent = source.m_startIndependent;
      m_finishIndependent = source.m_finishIndependent;
      m_earlyStart = source.m_earlyStart;
      m_earlyFinish = source.m_earlyFinish;
      m_resourceLeads = source.m_resourceLeads;
      m_durationMillis = source.m_durationMillis;
      m_fixedWork = source.m_fixedWork;
      if ( m_resourceSearches > 0 )
        m_timelineAssignments = new ArrayList<>( m_resourceSearches );
    }

    /********************************** getCalculatedDurationUnit ********************************/
    private Unit getCalculatedDurationUnit()
    {
      // measure fixed periods and fixed work in equivalent days and duration tasks in their target unit
      return m_fixedWork != null || m_enteredFinish != null ? Unit.DAYS : m_duration.getUnit();
    }

    /************************************ hasPositiveWorkTarget ***********************************/
    private boolean hasPositiveWorkTarget()
    {
      // only positive fixed work depends on resource allocation for completion
      return m_fixedWork != null && ( m_fixedWork.emptyBasis() || m_fixedWork.millis() > 0
          || usesResourceDays() && !m_fixedWork.dayHundredths().isZero() );
    }

    /*************************************** usesResourceDays *************************************/
    private boolean usesResourceDays()
    {
      // determine whether the resource's equivalent-day weight governs progress
      return m_fixedWork != null && m_fixedWork.dayHundredths() != null;
    }

    /**************************************** hasWorkClock *****************************************/
    private boolean hasWorkClock()
    {
      // positive fixed work uses the same task timing flow with either clock
      return m_workTarget != null || m_exactWorkTarget != null;
    }

    /*************************************** isClippedFinish **************************************/
    private boolean isClippedFinish( long end )
    {
      // identify the represented completion boundary where the last millisecond earns fractional credit
      if ( hasWorkClock() )
        return m_completion == end && m_fractionalCompletion;
      return m_finishFraction < 1.0
          && end == ( m_reservationWindow == null ? m_workEnd.toSerialMilliseconds() : m_reservationWindow.workEnd() );
    }
  }

  // distinguish a horizon from other task failures without consulting the explanation
  private enum FailureKind
  {
    TASK, HORIZON, FIXED_START_CONFLICT
  }

  // expected bounded calculation failures remain distinct from unexpected implementation errors
  static class TaskFailure extends IllegalArgumentException
  {
    private static final long serialVersionUID = 1L; // exception serialization version
    private final FailureKind m_kind;                // reason for replay and publication decisions

    /*************************************** constructor *****************************************/
    TaskFailure( String message )
    {
      // report an expected scheduling failure without a nested cause
      this( message, null, FailureKind.TASK );
    }

    /*************************************** constructor *****************************************/
    private TaskFailure( String message, FailureKind kind )
    {
      // distinguish a bounded failure by kind at its source
      this( message, null, kind );
    }

    /*************************************** constructor *****************************************/
    private TaskFailure( String message, RuntimeException cause )
    {
      // retain the original cause for date and arithmetic failures
      this( message, cause, FailureKind.TASK );
    }

    /*************************************** constructor *****************************************/
    private TaskFailure( String message, RuntimeException cause, FailureKind kind )
    {
      // keep the control state independent of the displayed message
      super( message, cause );
      m_kind = kind;
    }
  }

  // a required start later than the task's entered start
  private static final class FixedStartFailure extends TaskFailure
  {
    private static final long serialVersionUID = 1L; // exception serialization version
    private final DateTime    m_required;            // earliest start allowed by the link

    /*************************************** constructor *****************************************/
    private FixedStartFailure( String message, DateTime required )
    {
      // keep the date available when another task is blocked by this conflict
      super( message, FailureKind.FIXED_START_CONFLICT );
      m_required = required;
    }
  }

  // an unavailable prerequisite, propagated by dependent tasks for display
  private static final class PrerequisiteFailure extends TaskFailure
  {
    private static final long serialVersionUID = 1L; // exception serialization version

    /*************************************** constructor *****************************************/
    private PrerequisiteFailure( String message )
    {
      // identify the prerequisite blocking this task
      super( message );
    }
  }

  // a leaf could not validate a boundary until this summary link is admitted
  private static final class SummaryBlockFailure extends TaskFailure
  {
    private static final long       serialVersionUID = 1L; // exception serialization version
    private final SummaryLinks.Link m_link;                // link that withheld the boundary

    /*************************************** constructor *****************************************/
    private SummaryBlockFailure( SummaryProfile.Blocked blocked )
    {
      // retain the link identity separately from the displayed reason
      super( blocked.message() );
      m_link = blocked.link();
    }
  }

  // a duration can still use resources through the horizon even though its finish could not be established
  private static final class DurationCutoff extends TaskFailure
  {
    private static final long serialVersionUID = 1L; // exception serialization version

    /*************************************** constructor *****************************************/
    private DurationCutoff( String message, RuntimeException cause, FailureKind kind )
    {
      // retain the ordinary task explanation and any stored-range failure
      super( message, cause, kind );
    }
  }

  /***************************************** constructor *****************************************/
  // one calculation per instance; callers must serialize model edits throughout preparation and calculation.
  TaskDateCalculation( Plan plan )
  {
    // prepare an attempt that will use the caller's explicit horizon
    this( plan, false, false );
  }

  /***************************************** constructor *****************************************/
  TaskDateCalculation( Plan plan, boolean countCalendarWork, boolean measureAssignedWork )
  {
    // prepare a flat-plan calculation with optional assignment measurement
    this( plan, countCalendarWork, measureAssignedWork, false );
  }

  /******************************************* forPlan *******************************************/
  static TaskDateCalculation forPlan( Plan plan, boolean countCalendarWork )
  {
    // prepare a full plan attempt with allocation measurement and summary roll-ups
    return new TaskDateCalculation( plan, countCalendarWork, true, true );
  }

  /***************************************** constructor *****************************************/
  private TaskDateCalculation( Plan plan, boolean countCalendarWork, boolean measureAssignedWork,
      boolean includeSummaries )
  {
    // prepare private working data without changing inputs or retained calculated results
    m_countCalendarWork = countCalendarWork;
    m_workBudget = new ScheduleWorkBudget( MAX_CALENDAR_WORK );
    m_summaryProfile = null;
    m_trialStarts = null;
    m_postponement = null;
    m_trialBookings = Set.of();
    Objects.requireNonNull( plan, "plan" );

    // validate plan structure before allocating task states
    m_planStart = plan.getDefaultStart();
    if ( m_planStart == null )
      throw new InvalidInput( "Set a default start date in Plan Properties." );
    Tasks tasks = plan.getTasks();
    if ( tasks.size() > MAX_CALENDAR_WORK )
      throw new InvalidInput( "This plan has too many rows to schedule. Remove unused rows or split the plan." );
    var hierarchy = tasks.buildHierarchy();
    int taskCount = tasks.getNotNullCount();
    if ( taskCount > MAX_DATE_TASKS )
      throw new InvalidInput( "This plan has " + taskCount + " tasks. Scheduling supports " + MAX_DATE_TASKS
          + ". Split the plan or remove unused tasks." );

    // validate calendar ownership and build the dependency order once
    if ( plan.getDayTypes().size() > MAX_CALENDAR_WORK )
      throw new InvalidInput( "This plan has too many day types to schedule. Remove unused day types." );
    var ownedDays = new IdentityHashMap<DayType, Boolean>();
    for ( DayType day : plan.getDayTypes() )
      if ( day != null )
        ownedDays.put( day, Boolean.TRUE );
    Calendar calendar = plan.getDefaultCalendar();
    m_projectCalendar = calendar;
    int maxPeriods = validateCalendar( plan, calendar, ownedDays, "Project default calendar" );
    m_summaries = new SummaryCalculation( tasks, hierarchy, includeSummaries );
    var summaryLinks = m_summaries.size() > 1 ? new SummaryLinks( tasks, hierarchy, MAX_CALENDAR_WORK ) : null;
    m_summaryLinks = summaryLinks == null || summaryLinks.links().isEmpty() ? null : summaryLinks;
    m_statesByTask = new IdentityHashMap<>( taskCount );
    m_orderedTasks = orderTasks( tasks, taskCount, m_statesByTask, m_summaries.getSummaryRows() );
    m_hasFixedWork = m_orderedTasks.stream().anyMatch( state -> state.m_task.getTaskType().hasFixedWork() );

    // capture supported inputs and count bounded calendar searches
    var namedResources = new IdentityHashMap<Resource, NamedResource>();
    var workingGaps = new IdentityHashMap<Calendar, WorkingGaps>();
    Set<Calendar> validatedCalendars = Collections.newSetFromMap( new IdentityHashMap<>() );
    validatedCalendars.add( calendar );
    long calendarWork = (long) calendar.getNormals().size() + calendar.getExceptions().size();
    long searches = 0;
    long edges = m_summaryLinks == null ? 0 : m_summaryLinks.graphWork();
    if ( m_summaryLinks != null )
      for ( SummaryLinks.Link link : m_summaryLinks.links() )
      {
        Dependency dependency = link.dependency();
        if ( dependency.lag100ths != 0 && ( dependency.lagUnit == Unit.SECONDS || dependency.lagUnit == Unit.MINUTES
            || dependency.lagUnit == Unit.HOURS || dependency.lagUnit == Unit.DAYS ) )
          searches++;
      }
    var calendarWorkUnits = new CalendarWorkUnits( calendar, m_planStart );
    long assignmentCount = 0;
    boolean needsCoordinatedAllocation = false;
    for ( TaskState state : m_orderedTasks )
    {
      try
      {
        if ( !includeSummaries && state.m_task.getIndent() != 0 )
          throw new InvalidInput( "Outline tasks are not supported in date calculation" );
        searches += prepareTask( state, measureAssignedWork, calendarWorkUnits );
        searches += prepareDependencies( state );
        if ( state.m_task.getValue( Task.FIELD.Resources.ordinal() ) instanceof TaskResources assignments )
        {
          var pairs = new IdentityHashMap<Resource, NamedAssignment>();
          var requests = new ArrayList<GroupAssignmentAllocator.Request>();
          boolean coordinate = false;
          for ( TaskResources.Assignment assignment : assignments.assignments() )
          {
            var matches = plan.getResources().findByTag( assignment.tag() );
            if ( matches.isEmpty() )
              throw new InvalidInput( "No resource matches '" + assignment.tag() + "'." );

            // a single match by a group tag still follows group assignment rules
            boolean direct = matches.stream().anyMatch( resource -> assignment.tag().equals( resource.getInitials() )
                || assignment.tag().equals( resource.getValue( Resource.FIELD.Name.ordinal() ) ) );
            if ( direct && matches.size() != 1 )
              throw new InvalidInput(
                  "'" + assignment.tag() + "' matches more than one resource. Use a unique name or initials."
                      + "\nMatches: " + matches.get( 0 ).getInitials() + ", " + matches.get( 1 ).getInitials()
                      + ( matches.size() > 2 ? ", and others." : "." ) );
            assignmentCount += matches.size();
            if ( assignmentCount > MAX_CALENDAR_WORK )
              throw new InvalidInput(
                  "This plan has too many resource assignments to schedule. Review large resource groups." );

            // resolve percentage caps from configured capacity before considering calendars or other requests
            boolean percentage = assignment.mode() == TaskResources.QuantityMode.PERCENT;
            boolean allAvailable = assignment.mode() == TaskResources.QuantityMode.ALL_AVAILABLE
                || percentage && assignment.quantity() == 100;
            long maximum10000 = assignment.quantity() * 100L;
            if ( percentage && !allAvailable )
            {
              long totalCapacity100 = 0;
              for ( Resource resource : matches )
                totalCapacity100 += resource.getAvailableHundredths();
              maximum10000 = totalCapacity100 * assignment.quantity();
            }

            // use the independent allocation path only when it can represent a direct cap exactly
            boolean independent = direct && ( allAvailable || maximum10000 % 100 == 0 );
            int[] indexes = new int[matches.size()];
            int count = 0;
            for ( Resource resource : matches )
            {
              NamedResource named = namedResources.computeIfAbsent( resource,
                  match -> prepareResource( plan, match, assignment.tag(), workingGaps ) );
              int cap = independent && !allAvailable ? (int) Math.min( named.capacity100(), maximum10000 / 100 )
                  : named.capacity100();
              if ( cap > 0 && ( allAvailable || maximum10000 > 0 ) )
              {
                NamedAssignment pair = pairs.get( resource );
                if ( pair == null )
                {
                  pair = new NamedAssignment( state, cap );
                  pairs.put( resource, pair );
                  named.assignments().add( pair );
                  if ( state.m_timelineAssignments == null )
                    state.m_timelineAssignments = new ArrayList<>();
                  pair.m_groupIndex = state.m_timelineAssignments.size();
                  state.m_timelineAssignments.add( pair );
                  state.m_resourceSearches++;
                }
                else
                  coordinate = true;

                indexes[count++] = pair.m_groupIndex;
              }

              Calendar resourceCalendar = named.calendar();
              if ( validatedCalendars.add( resourceCalendar ) )
              {
                calendarWork += (long) resourceCalendar.getNormals().size() + resourceCalendar.getExceptions().size();
                if ( calendarWork + plan.getDayTypes().size() > MAX_CALENDAR_WORK )
                  throw new InvalidInput(
                      "Resource calendars exceed the scheduling limit. Review their patterns and exceptions." );
                maxPeriods = Math.max( maxPeriods, validateCalendar( plan, resourceCalendar, ownedDays,
                    "Resource calendar '" + resourceCalendar.getName() + "'" ) );
              }
            }
            if ( count > 0 )
            {
              long maximum = allAvailable ? GroupAssignmentAllocator.ALL_AVAILABLE : maximum10000;
              requests.add( new GroupAssignmentAllocator.Request( maximum, Arrays.copyOf( indexes, count ) ) );
              coordinate |= !independent;
            }
          }

          if ( coordinate )
          {
            state.m_groupAllocator = new GroupAssignmentAllocator( state.m_resourceSearches, requests );
            needsCoordinatedAllocation = true;
          }
        }
      }
      catch ( InvalidInput failure )
      {
        throw new InvalidInput( "Task " + state.m_taskNumber + ": " + failure.getMessage(), failure );
      }
      edges += state.m_predecessors == null ? 0 : state.m_predecessors.length;
    }

    if ( m_hasEarlyBoundaries )
      prepareEarlyBoundaries();

    // charge actual visits across all trials, including when the caller supplied a horizon
    m_calendar = countCalendarWork || m_summaryLinks != null || !m_leadSuccessors.isEmpty()
        || !m_deferredFinishTasks.isEmpty() ? date -> visitCalendarDate( calendar, date ) : calendar;

    // capture plan order once so interval ordering and totals are independent of assignment order
    m_namedResources = new ArrayList<>();
    if ( !namedResources.isEmpty() )
      for ( int row = 1; row < plan.getResources().size(); row++ )
      {
        NamedResource named = namedResources.remove( plan.getResource( row ) );
        if ( named != null && !named.assignments().isEmpty() )
          m_namedResources.add( named );
      }
    if ( !namedResources.isEmpty() )
    {
      // recover the task and tag only if a lookup returned a resource outside the plan
      for ( TaskState state : m_orderedTasks )
        if ( state.m_task.getValue( Task.FIELD.Resources.ordinal() ) instanceof TaskResources assignments )
          for ( TaskResources.Assignment assignment : assignments.assignments() )
            if ( plan.getResources().findByTag( assignment.tag() ).stream().anyMatch( namedResources::containsKey ) )
              throw new InvalidInput( "Task " + state.m_taskNumber + ": A resource for '" + assignment.tag()
                  + "' is missing. Check Resources." );
      throw new InvalidInput( "A task refers to a missing resource. Check its Resources field." );
    }
    m_unassigned = m_namedResources.isEmpty() ? null : plan.getResource( 0 );
    m_needsCoordinatedAllocation = needsCoordinatedAllocation;

    // admit graph and calendar configuration work before any date searches
    m_maxPeriods = maxPeriods;
    m_calendarSearches = searches;
    m_baseWork = (long) tasks.size() + edges + plan.getDayTypes().size() + calendarWork + assignmentCount
        + calendarWorkUnits.m_visits;
    if ( m_baseWork > MAX_CALENDAR_WORK )
      throw new InvalidInput( "The plan exceeds the scheduling limit. Review its calendars and task links." );
  }

  /***************************************** constructor *****************************************/
  private TaskDateCalculation( TaskDateCalculation source, LeadComponent component, ReplayCandidate candidate,
      ScheduleWorkBudget budget )
  {
    // replay a connected set with the selected ordinary profile and any additional postponement
    this( source, component.m_tasks, component.m_resources, candidate, null, source.m_summaryProfile, budget );
  }

  /***************************************** constructor *****************************************/
  private TaskDateCalculation( TaskDateCalculation source, List<TaskState> tasks, List<NamedResource> resources,
      ReplayCandidate candidate, SummaryCalculation summaries, SummaryProfile summaryProfile,
      ScheduleWorkBudget budget )
  {
    // replay captured inputs with fresh leaf state and the original run's remaining budget
    m_planStart = source.m_planStart;
    m_summaries = summaries;
    m_summaryLinks = null;
    m_summaryProfile = summaryProfile;
    m_unassigned = source.m_unassigned;
    m_maxPeriods = source.m_maxPeriods;
    m_calendarSearches = source.m_calendarSearches;
    m_baseWork = source.m_baseWork;
    m_hasFixedWork = source.m_hasFixedWork;
    m_needsCoordinatedAllocation = source.m_needsCoordinatedAllocation;
    boolean repair = budget != source.m_workBudget;
    m_countCalendarWork = summaries != null || source.m_countCalendarWork || repair;
    m_hasEarlyBoundaries = source.m_hasEarlyBoundaries;
    m_workBudget = budget;
    m_trialStarts = candidate.profile();
    m_postponement = candidate.postponement();
    m_trialBookings = candidate.bookings();
    m_projectCalendar = source.m_projectCalendar;
    m_calendar = repair ? date -> visitCalendarDate( m_projectCalendar, date ) : source.m_calendar;

    m_statesByTask = new IdentityHashMap<>( tasks.size() );
    m_orderedTasks = new ArrayList<>( tasks.size() );
    for ( TaskState prepared : tasks )
    {
      TaskState state = new TaskState( prepared );
      m_statesByTask.put( state.m_task, state );
      m_orderedTasks.add( state );
      if ( state.m_resourceLeads != null )
        m_leadSuccessors.add( state );
      if ( state.m_deferredFinishLinks != null )
        m_deferredFinishTasks.add( state );
    }

    // clone physical pairs so held quantities and allocation indices never leak between trials
    m_namedResources = new ArrayList<>( resources.size() );
    for ( NamedResource prepared : resources )
    {
      var pairs = new ArrayList<NamedAssignment>( prepared.assignments().size() );
      for ( NamedAssignment assignment : prepared.assignments() )
      {
        TaskState state = m_statesByTask.get( assignment.m_task.m_task );
        var pair = new NamedAssignment( state, assignment.m_cap100 );
        pair.m_groupIndex = assignment.m_groupIndex;
        pairs.add( pair );
      }
      m_namedResources.add( new NamedResource( prepared.resource(), prepared.calendar(), prepared.start(),
          prepared.end(), prepared.capacity100(), pairs, prepared.gaps() ) );
    }
  }

  /*************************************** visitCalendarDate *************************************/
  private DayType visitCalendarDate( Calendar calendar, Date date )
  {
    // charge the shared budget before reading the requested calendar date
    m_workBudget.reserveCalendarVisit();
    return calendar.getDayType( date );
  }

  /*************************************** getLeadSearchWork *************************************/
  LeadSearchWork getLeadSearchWork()
  {
    // report deterministic work counters for lead-search regressions and benchmarks
    return new LeadSearchWork( m_leadTrialCount, m_leadTrialTaskVisits, m_workBudget.getCalendarVisits(),
        m_workBudget.getIntervalWork(), m_contentionTrialCount );
  }

  /************************************** getSummaryTrialCount ***********************************/
  int getSummaryTrialCount()
  {
    // count replayed candidates, excluding the initial safe fallback
    return m_summaryTrialCount;
  }

  /*********************************** getCalculationLimitReason *********************************/
  String getCalculationLimitReason()
  {
    // report whether the attempt reached a run-wide calculation limit
    return m_workBudget.getStopReason();
  }

  /**************************************** getTaskCount *****************************************/
  int getTaskCount()
  {
    return m_orderedTasks.size();
  }

  /***************************************** admitDates ******************************************/
  AdmittedCalculation<TaskTiming> admitDates( DateTime limit )
  {
    // admit staging of task dates only
    return admit( limit, false, 0, state -> state.m_timing );
  }

  /**************************************** admitResults *****************************************/
  AdmittedCalculation<TaskResult> admitResults( DateTime limit )
  {
    // admit staging of dates, quantities and warnings for ordinary tasks
    return admit( limit, true, 0, this::calculateTaskResult );
  }

  /************************************ admitResultsWithProject **********************************/
  AdmittedCalculation<TaskResult> admitResultsWithProject( DateTime limit )
  {
    // admit leaf results and budget duration measurement for each included summary and the project

    // a summary duration can span the whole admitted interval even for instantaneous children
    return admit( limit, true, m_orderedTasks.isEmpty() ? 0 : m_summaries.size(), this::calculateTaskResult );
  }

  /******************************************* admit *********************************************/
  private <T> AdmittedCalculation<T> admit( DateTime limit, boolean quantities, int extraCalendarSearches,
      Function<TaskState, T> stageTask )
  {
    // admit a single-use calculation after checking its horizon and applicable workload limit
    if ( m_calculationStarted )
      throw new IllegalStateException( "Date calculation has already started" );

    // keep horizon admission separate from input preflight; neither phase searches calendar dates
    m_admission = null;
    Objects.requireNonNull( limit, "limit" );
    if ( !m_countCalendarWork )
      checkEstimatedWork( limit, quantities, extraCalendarSearches );

    // retain the checked horizon and measurement scope for the later pass
    var admission = new AdmittedCalculation<>( limit, quantities, stageTask );
    m_admission = admission;
    return admission;
  }

  /************************************** checkEstimatedWork *************************************/
  private void checkEstimatedWork( DateTime limit, boolean quantities, int extraCalendarSearches )
  {
    // check whether the supplied horizon can be searched within the estimated workload limit
    long limitMillis = limit.toSerialMilliseconds();
    long earliestMillis = limitMillis;
    long searches = m_calendarSearches + extraCalendarSearches;
    for ( TaskState state : m_orderedTasks )
    {
      DateTime start = state.m_enteredStart == null ? m_planStart : state.m_enteredStart;
      long startMillis = start.toSerialMilliseconds();
      if ( startMillis > limitMillis )
        throw new InvalidInput( "Task " + state.m_taskNumber + ": Start " + warningDate( start )
            + " is after the scheduling limit of " + warningDate( limit ) + ". Move "
            + ( state.m_enteredStart == null ? "the default start" : "Start" ) + " earlier." );
      earliestMillis = Math.min( earliestMillis, startMillis );

      // budget duration and resource work measurement even when a task might fail or finish at its start
      if ( quantities )
      {
        Unit unit = state.getCalculatedDurationUnit();
        if ( unit == Unit.SECONDS || unit == Unit.MINUTES || unit == Unit.HOURS || unit == Unit.DAYS )
          searches++;
        searches += state.m_resourceSearches;
      }
    }

    // include a spare date for stored 24:00 starts and both period scans on a completion date.
    long days = Math.floorDiv( limitMillis, Time.MILLIS_PER_DAY ) - Math.floorDiv( earliestMillis, Time.MILLIS_PER_DAY )
        + 2;
    long periodWork = 2L * m_maxPeriods + 1;
    // divide the remaining budget before multiplying, including extremely distant calculation limits.
    if ( searches > 0 && days > ( MAX_CALENDAR_WORK - m_baseWork ) / searches / periodWork )
      throw new InvalidInput(
          "Scheduling would need to check too many calendar dates. Review long task spans and gaps in working time." );
  }

  /**************************************** validateCalendar *************************************/
  private static int validateCalendar( Plan plan, Calendar calendar, IdentityHashMap<DayType, Boolean> ownedDays,
      String label )
  {
    // validate calendar ownership and structure, returning the largest work-period count
    var calendars = plan.getCalendars();
    boolean ownedCalendar = false;
    // value equality cannot make a distinct calendar belong to this plan
    for ( int index = 0; calendar != null && index < calendars.size(); index++ )
      if ( calendars.get( index ) == calendar )
      {
        ownedCalendar = true;
        break;
      }
    if ( !ownedCalendar )
      throw new InvalidInput( label + " is missing from this plan. Choose a calendar from this plan." );
    if ( calendar.getAnchor() == null )
      throw new InvalidInput( label + " needs a start date." );
    if ( calendar.getNormals().isEmpty() || calendar.getNormals().size() > 99 )
      throw new InvalidInput( label + " needs a repeating pattern of 1 to 99 days." );
    if ( (long) plan.getDayTypes().size() + calendar.getNormals().size()
        + calendar.getExceptions().size() > MAX_CALENDAR_WORK )
      throw new InvalidInput( label + " is too large to schedule. Review its repeating pattern and exceptions." );

    int maxPeriods = 0;
    var pattern = calendar.getNormals();
    for ( int index = 0; index < pattern.size(); index++ )
    {
      DayType day = pattern.get( index );
      if ( day == null || !ownedDays.containsKey( day ) )
        throw new InvalidInput( label + ": Choose a day type for day " + ( index + 1 ) + " of the repeating pattern." );
      maxPeriods = Math.max( maxPeriods, day.getWorkPeriods().size() );
    }
    for ( var exception : calendar.getExceptions().entrySet() )
    {
      Date date = exception.getKey();
      DayType day = exception.getValue();
      if ( date == null )
        throw new InvalidInput( label + " has an exception with no date." );
      if ( day == null || !ownedDays.containsKey( day ) )
        throw new InvalidInput( label + ": Choose a day type for the " + date + " exception." );
      maxPeriods = Math.max( maxPeriods, day.getWorkPeriods().size() );
    }
    return maxPeriods;
  }

  /***************************************** prepareTask *****************************************/
  private static int prepareTask( TaskState state, boolean measureAssignedWork, CalendarWorkUnits calendarWorkUnits )
  {
    // validate supported task inputs, capture calculation values and count bounded calendar searches
    Task task = state.m_task;
    TaskType type = task.getTaskType();
    boolean fixedWork = type.hasFixedWork();
    if ( fixedWork ? !measureAssignedWork
        : type != TaskType.ASAP_FIXED_DURATION && type != TaskType.START_ON_DURATION && type != TaskType.FIXED_PERIOD )
      throw new InvalidInput(
          "Only ASAP-duration, Start-on-duration and Fixed period tasks are supported in date calculation" );
    if ( !measureAssignedWork && task.getValue( Task.FIELD.Resources.ordinal() ) != null )
      throw new InvalidInput( "Resource assignments are not supported in date calculation" );
    if ( task.getPriority() < 0 || task.getPriority() > 999 )
      throw new InvalidInput( "Priority must be between 0 and 999" );

    // only duration targets may need a calendar search to establish the normal finish
    int searches = 0;
    if ( fixedWork )
    {
      TimeSpan work = TimeSpan.parse( task.getValue( Task.FIELD.Work.ordinal() ) );
      if ( work == null )
        throw new InvalidInput( "Enter the required Work." );
      state.m_fixedWork = switch ( work.getUnit() )
      {
        case SECONDS, MINUTES, HOURS -> new FixedWorkTarget( IntervalProgress.toTargetMillis( work ), null, false );
        case DAYS -> new FixedWorkTarget( 0, ExactFraction.of( work.getQuantity(), 1 ), false );
        case WEEKS, MONTHS, YEARS -> {
          ExactFraction days = calendarWorkUnits.dayHundredths( work );
          yield new FixedWorkTarget( 0, days, work.getQuantity() > 0 && days.isZero() );
        }
      };
    }
    else if ( type != TaskType.FIXED_PERIOD )
    {
      state.m_duration = TimeSpan.parse( task.getValue( Task.FIELD.Duration.ordinal() ) );
      if ( state.m_duration == null )
        throw new InvalidInput( "Enter a Duration." );
      if ( state.m_duration.getQuantity() == 0 )
        state.m_durationMillis = 0;
      else
        state.m_durationMillis = switch ( state.m_duration.getUnit() )
        {
          case SECONDS, MINUTES, HOURS -> IntervalProgress.toTargetMillis( state.m_duration );
          case DAYS, WEEKS, MONTHS, YEARS -> -1;
        };
      if ( state.m_durationMillis > 0 || state.m_duration.getUnit() == Unit.DAYS && state.m_duration.getQuantity() > 0 )
        searches++;
    }

    state.m_rounding = TimeSpan.parse( task.getValue( Task.FIELD.Rounding.ordinal() ) );
    state.m_deadline = (DateTime) task.getValue( Task.FIELD.Deadline.ordinal() );
    if ( state.m_rounding != null && state.m_rounding.getQuantity() == 0 )
      throw new InvalidInput( "End rounding must be positive or blank." );
    if ( type.hasFixedStart() )
    {
      TaskTiming timing = task.getTiming();
      state.m_enteredStart = timing.getStart();
      if ( state.m_enteredStart == null )
        throw new InvalidInput( "Enter a Start date." );
      if ( type == TaskType.FIXED_PERIOD )
      {
        state.m_enteredFinish = timing.getEnd();
        if ( state.m_enteredFinish == null )
          throw new InvalidInput( "Enter an End date." );

        // compare instants while preserving the entered notation for equivalent midnight values
        if ( state.m_enteredFinish.toSerialMilliseconds() < state.m_enteredStart.toSerialMilliseconds() )
          throw new InvalidInput( "End " + warningDate( state.m_enteredFinish ) + " is before start "
              + warningDate( state.m_enteredStart ) + "." );
      }
    }

    return searches;
  }

  /*************************************** prepareResource ***************************************/
  private static NamedResource prepareResource( Plan plan, Resource resource, String tag,
      IdentityHashMap<Calendar, WorkingGaps> workingGaps )
  {
    // capture this resource's availability, effective calendar and physical capacity once
    long start = resource.getStart().toSerialMilliseconds();
    long end = resource.getEnd().toSerialMilliseconds();
    // the stored end date is inclusive, so its 24:00 must follow the start's 00:00
    if ( end <= start )
      throw new InvalidInput( "Availability for '" + tag + "' ends before it starts." );
    int available = resource.getAvailableHundredths();
    Calendar calendar = resource.getCalendar();
    if ( calendar == null )
      calendar = plan.getDefaultCalendar();
    var gaps = workingGaps.computeIfAbsent( calendar, WorkingGaps::new );
    return new NamedResource( resource, calendar, start, end, available, new ArrayList<>(), gaps );
  }

  /************************************* prepareDependencies *************************************/
  private int prepareDependencies( TaskState state )
  {
    // classify the task's boundaries in graph order while validating links and counting searches
    state.m_startIndependent = !state.hasPositiveWorkTarget() || state.m_enteredStart != null;
    state.m_finishIndependent = !state.hasPositiveWorkTarget();
    if ( state.m_predecessors == null )
      return 0;

    int searches = 0;
    for ( Dependency dependency : state.m_predecessors )
    {
      if ( dependency.type == null )
        throw new InvalidInput( "Choose a link type in Predecessors." );
      if ( dependency.lagUnit == null )
        throw new InvalidInput( "Choose a time unit for the link offset." );

      // dates-first plans have no allocation-dependent boundaries to check
      TaskState predecessor = m_hasFixedWork ? m_statesByTask.get( dependency.task ) : null;
      boolean independent = !m_hasFixedWork || isIndependentBoundary( predecessor, dependency.type );
      boolean constrainsStart = dependency.type.constrainsSuccessorStart();
      boolean workingTimeLag = dependency.lagUnit == Unit.SECONDS || dependency.lagUnit == Unit.MINUTES
          || dependency.lagUnit == Unit.HOURS;
      if ( dependency.lag100ths != 0 && ( workingTimeLag || dependency.lagUnit == Unit.DAYS ) )
        searches++;

      if ( !constrainsStart )
      {
        // fixed periods and fixed-start durations can try a window before their SF source validates
        boolean trialFixedWindow = !independent && dependency.type == DependencyType.SF && state.m_enteredStart != null
            && state.m_fixedWork == null && predecessor.m_enteredStart != null;
        boolean trialFixedWork = m_hasFixedWork && dependency.type == DependencyType.FF && state.m_enteredStart == null
            && state.hasPositiveWorkTarget() && !state.usesResourceDays() && predecessor.hasPositiveWorkTarget()
            && !predecessor.usesResourceDays();
        if ( ( trialFixedWindow && dependency.lag100ths == 0 )
            || ( trialFixedWork && ( dependency.lag100ths == 0 || workingTimeLag ) ) )
        {
          if ( state.m_deferredFinishLinks == null )
          {
            state.m_deferredFinishLinks = new ArrayList<>();
            m_deferredFinishTasks.add( state );
          }
          state.m_deferredFinishLinks.add( dependency );
          state.m_finishIndependent = false;
          continue;
        }
        if ( trialFixedWork )
          throw new InvalidInput(
              "Use working seconds, minutes, or hours for link " + dependencyLinkText( dependency ) + "." );

        if ( m_hasFixedWork )
          validateMixedFinishDependency( state, dependency, predecessor, independent );
        if ( state.m_finishDependencies == null )
        {
          state.m_finishDependencies = new ArrayList<>();
          // an ASAP working target can need one reverse scan in addition to its normal forward scan
          if ( state.m_enteredStart == null && ( state.m_durationMillis > 0
              || state.m_duration.getUnit() == Unit.DAYS && state.m_duration.getQuantity() > 0 ) )
            searches++;
        }
        state.m_finishDependencies.add( dependency );
      }

      // an ASAP finish constraint can move the start; a fixed start is validated on its own
      if ( constrainsStart || state.m_enteredStart == null )
        state.m_startIndependent &= independent;
      state.m_finishIndependent &= independent;

      if ( constrainsStart && dependency.lag100ths < 0 && m_hasFixedWork )
      {
        m_hasEarlyBoundaries = true;
        if ( independent )
          requireEarlyBoundary( predecessor, dependency.type );
        else
        {
          if ( state.m_resourceLeads == null )
          {
            state.m_resourceLeads = new ArrayList<>();
            m_leadSuccessors.add( state );
          }
          state.m_resourceLeads.add( dependency );
        }
      }
    }

    boolean deferredFixedWindow = state.m_deferredFinishLinks != null && state.m_enteredStart != null;
    if ( m_hasFixedWork && ( state.m_finishDependencies != null || deferredFixedWindow ) )
    {
      // even a speculative booking needs its own start validated before the timeline begins
      if ( !state.m_startIndependent )
      {
        Dependency link = state.m_deferredFinishLinks == null ? state.m_finishDependencies.getFirst()
            : state.m_deferredFinishLinks.getFirst();
        throw new InvalidInput( "Link " + dependencyLinkText( link )
            + " needs this task's start before resources can be assigned. Review the link.\n"
            + blockingPrerequisite( state, true ) );
      }
      state.m_earlyStart = true;
      state.m_earlyFinish = true;
      m_hasEarlyBoundaries = true;
    }
    return searches;
  }

  /************************************ validateMixedFinishDependency ****************************/
  private void validateMixedFinishDependency( TaskState state, Dependency dependency, TaskState predecessor,
      boolean independent )
  {
    // require an independent source boundary and a successor whose finish is based on dates
    if ( state.m_fixedWork != null )
      throw new InvalidInput( "Link " + dependencyLinkText( dependency )
          + " needs a duration or Fixed period task. Change the link or task type." );
    if ( !independent )
    {
      boolean start = dependency.type.usesPredecessorStart();
      throw new InvalidInput(
          "Link " + dependencyLinkText( dependency ) + " needs the preceding task's " + ( start ? "start" : "finish" )
              + " before resources can be assigned. Review the link.\n" + blockingPrerequisite( predecessor, start ) );
    }
  }

  /************************************* blockingPrerequisite ************************************/
  private String blockingPrerequisite( TaskState state, boolean start )
  {
    // follow blocking links to the task whose start or finish needs resource scheduling
    while ( true )
    {
      if ( state.hasPositiveWorkTarget() && ( !start || state.m_enteredStart == null ) )
        break;
      if ( !start && state.m_deferredFinishLinks != null )
        return "Task " + state.m_taskNumber + " needs resources to finish (link "
            + dependencyLinkText( state.m_deferredFinishLinks.getFirst() ) + ").";

      Dependency blocking = null;
      if ( state.m_predecessors != null )
        for ( Dependency dependency : state.m_predecessors )
        {
          // a finish link can move an ASAP start but cannot change an entered start
          if ( start && state.m_enteredStart != null && !dependency.type.constrainsSuccessorStart() )
            continue;
          if ( !isIndependentBoundary( m_statesByTask.get( dependency.task ), dependency.type ) )
          {
            blocking = dependency;
            break;
          }
        }

      if ( blocking == null )
        break;
      state = m_statesByTask.get( blocking.task );
      start = blocking.type.usesPredecessorStart();
    }
    return "Task " + state.m_taskNumber + " needs resources to " + ( start ? "start." : "finish." );
  }

  /************************************* prepareEarlyBoundaries **********************************/
  private void prepareEarlyBoundaries()
  {
    // walk backward so prerequisites of newly marked tasks are marked before their turn
    for ( int index = m_orderedTasks.size() - 1; index >= 0; index-- )
    {
      TaskState state = m_orderedTasks.get( index );
      if ( state.m_earlyStart && state.m_predecessors != null )
        for ( Dependency dependency : state.m_predecessors )
          if ( dependency.type.constrainsSuccessorStart() )
            requireEarlyBoundary( m_statesByTask.get( dependency.task ), dependency.type );
      if ( state.m_earlyFinish && state.m_finishDependencies != null )
        for ( Dependency dependency : state.m_finishDependencies )
          requireEarlyBoundary( m_statesByTask.get( dependency.task ), dependency.type );
    }
  }

  /*********************************** isIndependentBoundary *************************************/
  boolean isIndependentBoundary( Task task, DependencyType type )
  {
    // inspect the prepared boundary without running date calculations or validating its value
    return isIndependentBoundary( m_statesByTask.get( task ), type );
  }

  /*********************************** isIndependentBoundary *************************************/
  private static boolean isIndependentBoundary( TaskState state, DependencyType type )
  {
    // a start and a rounded finish can have different prerequisite boundaries
    return type.usesPredecessorStart() ? state.m_startIndependent : state.m_finishIndependent;
  }

  /************************************* requireEarlyBoundary ************************************/
  private static void requireEarlyBoundary( TaskState state, DependencyType type )
  {
    // validating a predecessor finish also requires validating its start
    state.m_earlyStart = true;
    if ( !type.usesPredecessorStart() )
      state.m_earlyFinish = true;
  }

  /************************************* calculateTaskTiming *************************************/
  private void calculateTaskTiming( TaskState state, DateTime limit )
  {
    // calculate all dates on the dates-first path
    calculateTaskTiming( state, limit, false );
  }

  /************************************ calculateResourceLeads ***********************************/
  private AllocationStore calculateResourceLeads( DateTime limit )
  {
    // establish a coherent fallback before any speculative starts or extra interval work
    AllocationStore fallback = new SharedTimeline( limit ).calculate();
    if ( m_workBudget.getStopReason() != null )
    {
      for ( TaskState state : m_leadSuccessors )
        if ( state.m_pendingResourceLead )
          retainLeadIssue( state, null );
      return fallback;
    }

    var components = findLeadComponents( Set.of() );
    m_leadComponents = components;
    try
    {
      for ( LeadComponent component : components )
      {
        LeadTrial baseline = evaluateLeadTrial( component.m_leads );
        component.m_issues.putAll( baseline.issues() );
        addLeadProfile( component.m_profiles, baseline.shifted() );
        addLeadProfile( component.m_profiles, baseline.boundaries() );
        addLeadProfile( component.m_profiles, Map.of() );

        // keep a late candidate available even if early guide work prevents its predecessor from finishing
        var lateFinishes = new LinkedHashMap<Integer, DateTime>();
        for ( TaskState state : component.m_deferredFinishes )
          if ( state.hasPositiveWorkTarget() )
            for ( Dependency link : state.m_deferredFinishLinks )
            {
              TaskState predecessor = m_statesByTask.get( link.task );
              DateTime finish = predecessor.m_timing.getRoundedEnd();
              if ( finish != null )
                lateFinishes.merge( state.m_taskNumber, finish, TaskDateCalculation::laterDate );
            }
        if ( !lateFinishes.isEmpty() )
          addLeadProfile( component.m_lateProfiles, withFinishFloors( baseline.shifted(), lateFinishes ) );
      }
    }
    catch ( TaskFailure failure )
    {
      // the baseline evidence also consumes the shared calendar budget
      return mergeLeadResults( components, fallback );
    }

    // advance each connected set in turn so repeated trials cannot monopolise the search
    boolean tried;
    do
    {
      tried = false;
      for ( LeadComponent component : components )
      {
        if ( m_workBudget.getStopReason() != null )
          break;
        boolean needsBooking = component.verifiedBookingCount() < component.m_bookings.size();
        if ( component.m_triedReplays.size() >= 2 * MAX_LEAD_TRIALS
            || component.m_verifiedStarts == component.m_leads.size() && !needsBooking )
          continue;

        Map<Integer, DateTime> profile = component.nextProfile();
        if ( profile != null && !component.m_bookings.isEmpty() )
        {
          replayLeadComponent( component, limit, new ReplayCandidate( profile, component.m_bookings ) );
          tried = true;
        }

        if ( m_workBudget.getStopReason() != null )
          break;

        // retry a failed booking set and keep the option of verifying ordinary leads alone
        if ( !component.m_bookingRetries.isEmpty() )
        {
          var candidate = component.m_bookingRetries.removeFirst();
          replayLeadComponent( component, limit, candidate );
          tried = true;
        }
        if ( profile != null && m_workBudget.getStopReason() == null
            && component.m_verifiedStarts < component.m_leads.size() )
        {
          replayLeadComponent( component, limit, new ReplayCandidate( profile, Set.of() ) );
          tried = true;
        }
      }
    }
    while ( tried && m_workBudget.getStopReason() == null );

    if ( m_summaryProfile == null && m_workBudget.getStopReason() == null
        && components.stream().anyMatch( component -> component.m_verifiedStarts < component.m_leads.size() ) )
      m_workBudget.recordStopReason( "Could not verify some task overlaps." );
    return mergeLeadResults( components, fallback );
  }

  /************************************* findLeadComponents **************************************/
  private List<LeadComponent> findLeadComponents( Set<TaskState> conflicts )
  {
    // join every dependency and every possible conflict over a physical resource, irrespective of tag or timing
    var parents = new IdentityHashMap<TaskState, TaskState>( m_orderedTasks.size() );
    for ( TaskState state : m_orderedTasks )
      parents.put( state, state );
    for ( TaskState state : m_orderedTasks )
      if ( state.m_predecessors != null )
        for ( Dependency link : state.m_predecessors )
          joinLeadTasks( parents, state, m_statesByTask.get( link.task ) );
    for ( NamedResource resource : m_namedResources )
    {
      TaskState first = m_statesByTask.get( resource.assignments().getFirst().m_task.m_task );
      for ( NamedAssignment assignment : resource.assignments() )
        joinLeadTasks( parents, first, m_statesByTask.get( assignment.m_task.m_task ) );
    }

    // group speculative starts and bookings without changing the timeline's task or resource order
    var byRoot = new IdentityHashMap<TaskState, LeadComponent>();
    if ( conflicts.isEmpty() )
    {
      for ( TaskState lead : m_leadSuccessors )
        byRoot.computeIfAbsent( findLeadRoot( parents, lead ), root -> new LeadComponent() ).m_leads.add( lead );
      for ( TaskState fixed : m_deferredFinishTasks )
      {
        var component = byRoot.computeIfAbsent( findLeadRoot( parents, fixed ), root -> new LeadComponent() );
        component.m_deferredFinishes.add( fixed );
        component.m_bookings.add( fixed.m_taskNumber );
      }
    }
    else
    {
      // repair uses the selected ordinary profile and only needs components containing missed appointments
      for ( TaskState conflict : conflicts )
        byRoot.computeIfAbsent( findLeadRoot( parents, conflict ), root -> new LeadComponent() );
    }
    for ( TaskState task : m_orderedTasks )
    {
      LeadComponent component = byRoot.get( findLeadRoot( parents, task ) );
      if ( component != null )
        component.m_tasks.add( task );
    }
    for ( NamedResource resource : m_namedResources )
    {
      TaskState first = m_statesByTask.get( resource.assignments().getFirst().m_task.m_task );
      LeadComponent component = byRoot.get( findLeadRoot( parents, first ) );
      if ( component != null )
        component.m_resources.add( resource );
    }

    return byRoot.entrySet().stream().sorted( Comparator.comparingInt( entry -> entry.getKey().m_taskNumber ) )
        .map( Map.Entry::getValue ).toList();
  }

  /*************************************** joinLeadTasks *****************************************/
  private static void joinLeadTasks( Map<TaskState, TaskState> parents, TaskState first, TaskState second )
  {
    // retain the lowest task number as the stable key for this connected set
    TaskState a = findLeadRoot( parents, first );
    TaskState b = findLeadRoot( parents, second );
    if ( a.m_taskNumber < b.m_taskNumber )
      parents.put( b, a );
    else if ( b.m_taskNumber < a.m_taskNumber )
      parents.put( a, b );
  }

  /**************************************** findLeadRoot *****************************************/
  private static TaskState findLeadRoot( Map<TaskState, TaskState> parents, TaskState task )
  {
    // shorten the path during each lookup to keep repeated joins inexpensive
    TaskState parent = parents.get( task );
    while ( parent != task )
    {
      TaskState grandparent = parents.get( parent );
      parents.put( task, grandparent );
      task = parent;
      parent = grandparent;
    }
    return task;
  }

  /************************************* replayLeadComponent *************************************/
  private void replayLeadComponent( LeadComponent component, DateTime limit, ReplayCandidate candidate )
  {
    // charge each distinct date and booking combination within the existing replay allowance
    if ( component.m_triedReplays.size() >= 2 * MAX_LEAD_TRIALS || !component.m_triedReplays.add( candidate ) )
      return;

    var profile = candidate.profile();
    var bookings = candidate.bookings();
    m_leadTrialCount++;
    m_leadTrialTaskVisits += component.m_tasks.size();
    var trial = new TaskDateCalculation( this, component, candidate, m_workBudget );
    AllocationStore allocations = trial.new SharedTimeline( limit ).calculate();
    LeadTrial result = null;
    Set<Integer> failedBookings = Set.of();
    Map<Integer, DateTime> overlap = bookings.isEmpty() ? Map.of() : new LinkedHashMap<>();
    Map<Integer, DateTime> late = bookings.isEmpty() ? Map.of() : new LinkedHashMap<>();
    if ( m_workBudget.getStopReason() == null )
      try
      {
        if ( !bookings.isEmpty() )
          failedBookings = trial.verifyDeferredFinishes( limit, component.m_finishIssues, overlap, late );
        result = trial.evaluateLeadTrial( trial.m_leadSuccessors );
      }
      catch ( TaskFailure failure )
      {
        // validation consumes the same budget as the replay
      }
    if ( result == null )
      return;

    if ( failedBookings.isEmpty() )
    {
      result.issues().forEach( ( task, issue ) ->
      {
        // prefer a trial conflict or fill in a boundary previously unavailable for the same link
        LeadIssue previous = component.m_issues.get( task );
        if ( issue.fixedConflict() || previous == null
            || previous.link() == issue.link() && previous.boundary() == null && issue.boundary() != null )
          component.m_issues.put( task, issue );
      } );
      // prefer a verified booking when it retains as many lead starts as the current selection
      boolean addsBooking = bookings.size() > component.verifiedBookingCount();
      if ( result.valid() && ( result.validatedStarts() > component.m_verifiedStarts
          || addsBooking && result.validatedStarts() == component.m_verifiedStarts ) )
      {
        component.m_verifiedStarts = result.validatedStarts();
        component.m_selected = new VerifiedReplay( trial.m_statesByTask, allocations, candidate );
      }
    }

    // revalidate surviving bookings on their own timeline before publishing any of their work
    if ( !failedBookings.isEmpty() && failedBookings.size() < bookings.size() )
    {
      var remaining = new LinkedHashSet<>( bookings );
      remaining.removeAll( failedBookings );
      var retry = new ReplayCandidate( profile, Set.copyOf( remaining ) );
      if ( !component.m_triedReplays.contains( retry ) )
        component.m_bookingRetries.add( retry );
    }

    // retain existing FF floors while revising ordinary leads in the same component
    Map<Integer, DateTime> finishFloors = Map.of();
    if ( !profile.isEmpty() && !component.m_deferredFinishes.isEmpty() )
    {
      finishFloors = new LinkedHashMap<>();
      for ( TaskState state : component.m_deferredFinishes )
      {
        DateTime floor = profile.get( state.m_taskNumber );
        if ( floor != null )
          finishFloors.put( state.m_taskNumber, floor );
      }
    }

    var revised = withFinishFloors( result.shifted(), finishFloors );
    addLeadProfile( component.m_profiles, revised );
    addLeadProfile( component.m_profiles, withFinishFloors( result.boundaries(), finishFloors ) );
    if ( !overlap.isEmpty() )
      addLeadProfile( component.m_profiles, withFinishFloors( revised, overlap ) );
    if ( !late.isEmpty() )
      addLeadProfile( component.m_lateProfiles, withFinishFloors( revised, late ) );
  }

  /************************************* verifyDeferredFinishes **********************************/
  private Set<Integer> verifyDeferredFinishes( DateTime limit, Map<Task, FinishIssue> issues,
      Map<Integer, DateTime> overlap, Map<Integer, DateTime> late )
  {
    // validate every speculative booking against the required boundaries from the same allocation run
    var failed = new LinkedHashSet<Integer>();
    for ( TaskState state : m_deferredFinishTasks )
    {
      if ( !m_trialBookings.contains( state.m_taskNumber ) )
        continue;

      FinishIssue firstIssue = null;
      for ( Dependency link : state.m_deferredFinishLinks )
      {
        TaskState predecessor = m_statesByTask.get( link.task );
        DateTime finish = state.m_timing.getRoundedEnd();
        boolean usesStart = link.type.usesPredecessorStart();
        DateTime source = usesStart ? ( predecessor.m_startValidated ? predecessor.m_timing.getStart() : null )
            : predecessor.m_timing.getRoundedEnd();
        String issue;
        // zero-lag deferred SF uses an entered source start, even if its prerequisites prevent validation
        boolean fixedConflict = usesStart && finish != null
            && finish.toSerialMilliseconds() < predecessor.m_enteredStart.toSerialMilliseconds();
        if ( fixedConflict )
          issue = "Finish " + warningDate( finish ) + " is before the start of " + taskLabel( predecessor ) + " ("
              + warningDate( predecessor.m_enteredStart ) + "). Change the dates or link.";
        else if ( source == null )
        {
          if ( usesStart && predecessor.m_failure instanceof FixedStartFailure conflict )
            issue = "This booking would move " + taskLabel( predecessor ) + " past its fixed start of "
                + warningDate( predecessor.m_enteredStart ) + ". Move the booking or set the start to "
                + warningDate( conflict.m_required ) + " or later.";
          else
            issue = waitingFor( predecessor, link ).getMessage();
        }
        else
        {
          try
          {
            DateTime required = shiftDependencyBoundary( link, source, m_planStart, limit );
            if ( required == null && link.lag100ths >= 0 )
              issue = linkLimitReason( "Link " + dependencyLinkText( link ), limit );
            else if ( finish == null )
              issue = "Could not verify the finish for link " + dependencyLinkText( link )
                  + ". Check the linked tasks.";
            else if ( required != null && finish.toSerialMilliseconds() < required.toSerialMilliseconds() )
            {
              issue = "Link " + dependencyLinkText( link ) + " needs a finish at " + warningDate( required )
                  + " or later. Check the task dates or link.";
              if ( !usesStart )
              {
                overlap.merge( state.m_taskNumber, suggestWorkStart( state, required ),
                    TaskDateCalculation::laterDate );
                // the late trial must avoid holding capacity before the source finishes, even for a negative offset
                late.merge( state.m_taskNumber, laterDate( source, required ), TaskDateCalculation::laterDate );
              }
            }
            else
              continue;
          }
          catch ( ArithmeticException failure )
          {
            issue = "Link " + dependencyLinkText( link ) + " moves the date out of range. Check its offset.";
          }
        }

        if ( firstIssue == null || fixedConflict && !firstIssue.fixedConflict() )
          firstIssue = new FinishIssue( issue, fixedConflict );
      }
      if ( firstIssue != null )
      {
        FinishIssue previous = issues.get( state.m_task );
        if ( previous == null || !previous.fixedConflict() )
          issues.put( state.m_task, firstIssue );
        failed.add( state.m_taskNumber );
      }
    }
    return failed;
  }

  /**************************************** suggestWorkStart *************************************/
  private DateTime suggestWorkStart( TaskState state, DateTime required )
  {
    // use the observed working span to estimate a start that reaches the first acceptable normal finish
    DateTime actualStart = state.m_timing.getStart();
    DateTime actualFinish = state.m_timing.getEnd();
    long threshold = FinishBoundStart.normalThreshold( actualFinish.toSerialMilliseconds(),
        required.toSerialMilliseconds(), state.m_rounding );
    WorkingCalendar calendar = m_calendar;
    if ( state.m_timelineAssignments.size() == 1 )
    {
      Calendar resourceCalendar = state.m_timelineAssignments.getFirst().m_timelineResource.m_resource.calendar();
      calendar = date -> visitCalendarDate( resourceCalendar, date );
    }
    long workingMillis = calendar.workingMillisBetween( actualStart, actualFinish );
    if ( workingMillis > 0 )
    {
      // reverse from the last finish that misses the bound and move one millisecond past that start
      DateTime fence = DateTime.ofSerialMilliseconds( threshold - 1 );
      DateTime lastFailingStart = calendar.advanceWorkingMillis( fence, workingMillis, Direction.BACKWARD,
          actualStart );
      if ( lastFailingStart != null )
        return lastFailingStart.plusMilliseconds( 1 );
    }

    // a mixed resource window can earn work outside project hours; use its observed elapsed span as a candidate
    return actualStart.plusMilliseconds( threshold - actualFinish.toSerialMilliseconds() );
  }

  /**************************************** withFinishFloors *************************************/
  private static Map<Integer, DateTime> withFinishFloors( Map<Integer, DateTime> starts,
      Map<Integer, DateTime> finishes )
  {
    // retain the stronger floor when a task also has a resource-dependent start constraint
    if ( finishes.isEmpty() )
      return starts;
    var combined = new LinkedHashMap<>( starts );
    finishes.forEach( ( task, floor ) -> combined.merge( task, floor, TaskDateCalculation::laterDate ) );
    return combined;
  }

  /******************************************* laterDate *****************************************/
  private static DateTime laterDate( DateTime first, DateTime second )
  {
    // compare represented instants, including midnight stored as the prior date's 24:00
    return first.toSerialMilliseconds() >= second.toSerialMilliseconds() ? first : second;
  }

  /*************************************** mergeLeadResults **************************************/
  private AllocationStore mergeLeadResults( List<LeadComponent> components, AllocationStore fallback )
  {
    // replace task state and physical rows only for a whole verified set
    var replacements = new IdentityHashMap<Task, TaskState>();
    for ( LeadComponent component : components )
    {
      if ( component.m_selected != null )
        replacements.putAll( component.m_selected.states() );
      for ( TaskState fallbackLead : component.m_leads )
      {
        TaskState selected = replacements.getOrDefault( fallbackLead.m_task, fallbackLead );
        if ( selected.m_pendingResourceLead )
          retainLeadIssue( selected, component.m_issues.get( selected.m_task ) );
      }
      for ( TaskState fallbackTask : component.m_deferredFinishes )
      {
        if ( component.m_selected != null
            && component.m_selected.candidate().bookings().contains( fallbackTask.m_taskNumber ) )
          continue;

        TaskState selected = replacements.getOrDefault( fallbackTask.m_task, fallbackTask );
        FinishIssue issue = component.m_finishIssues.get( selected.m_task );
        if ( ( selected.m_startValidated || selected.hasPositiveWorkTarget() ) && issue != null )
        {
          selected.m_failure = new TaskFailure( "Task " + selected.m_taskNumber + ": " + issue.message() );
          setTiming( selected, selected.m_enteredStart, selected.m_enteredFinish, null );
        }
      }
    }
    var allocations = components.stream().filter( component -> component.m_selected != null )
        .map( component -> component.m_selected.allocations() ).toList();
    return mergeReplayResults( replacements, allocations, fallback );
  }

  /************************************** mergeReplayResults *************************************/
  private AllocationStore mergeReplayResults( Map<Task, TaskState> replacements, List<AllocationStore> replays,
      AllocationStore fallback )
  {
    // install complete replays for the affected components and keep the rest of the selected timeline
    if ( replacements.isEmpty() )
      return fallback;

    m_statesByTask.putAll( replacements );
    m_orderedTasks = m_orderedTasks.stream().map( state -> replacements.getOrDefault( state.m_task, state ) ).toList();

    // rebuild in plan order from the committed intervals, without recalculating or rounding their credits
    var builder = createAllocationBuilder();
    for ( int row = 0; row < fallback.size(); row++ )
      if ( !replacements.containsKey( fallback.getTask( row ) ) )
        appendLeadAllocation( builder, fallback, row );
    for ( AllocationStore allocations : replays )
      for ( int row = 0; row < allocations.size(); row++ )
        appendLeadAllocation( builder, allocations, row );
    return builder.build();
  }

  /************************************** appendLeadAllocation ***********************************/
  private static void appendLeadAllocation( AllocationStore.Builder builder, AllocationStore source, int row )
  {
    // bind unchanged interval values to their original leaf and physical resource
    builder.addInterval( source.getTask( row ), source.getResource( row ), source.getStartMillis( row ),
        source.getEndMillis( row ), source.getQuantity( row ), source.getWorkMillis( row ), source.getWorkDays( row ) );
  }

  /**************************************** addLeadProfile ***************************************/
  private static void addLeadProfile( List<Map<Integer, DateTime>> profiles, Map<Integer, DateTime> candidate )
  {
    // cap trials and avoid repeating a profile when shifting bounds cycles
    if ( profiles.size() < MAX_LEAD_TRIALS && !profiles.contains( candidate ) )
      profiles.add( candidate );
  }

  /*************************************** evaluateLeadTrial *************************************/
  private LeadTrial evaluateLeadTrial( List<TaskState> successors )
  {
    // validate actual starts against the boundaries produced by the same allocation timeline
    var shifted = new LinkedHashMap<Integer, DateTime>();
    var boundaries = new LinkedHashMap<Integer, DateTime>();
    var issues = new IdentityHashMap<Task, LeadIssue>();
    boolean valid = true;
    int validatedStarts = 0;
    for ( TaskState state : successors )
    {
      DateTime start = state.m_startValidated ? state.m_timing.getStart() : null;
      DateTime floor = state.m_enteredStart == null ? m_planStart : state.m_enteredStart;
      DateTime required = floor;
      DateTime latest = floor;
      boolean available = true;
      Dependency observedLink = null;
      DateTime observedBoundary = null;
      Dependency requiredLink = null;
      DateTime requiredBoundary = null;
      for ( Dependency dependency : state.m_resourceLeads )
      {
        boolean usesStart = dependency.type.usesPredecessorStart();
        DateTime boundary = leadBoundary( dependency );
        if ( boundary == null )
        {
          available = false;
          issues.putIfAbsent( state.m_task, new LeadIssue( dependency, null, null, false ) );
          continue;
        }
        if ( observedLink == null )
        {
          observedLink = dependency;
          observedBoundary = boundary;
        }
        if ( boundary.toSerialMilliseconds() > floor.toSerialMilliseconds() )
        {
          DateTime bound = DependencyBounds.calculateRequiredDate( dependency, usesStart ? boundary : null,
              usesStart ? null : boundary, m_calendar, floor );
          if ( bound != null && bound.toSerialMilliseconds() > required.toSerialMilliseconds() )
          {
            required = bound;
            requiredLink = dependency;
            requiredBoundary = boundary;
          }
          if ( boundary.toSerialMilliseconds() > latest.toSerialMilliseconds() )
            latest = boundary;
        }
      }

      if ( start != null )
      {
        if ( available && start.toSerialMilliseconds() >= required.toSerialMilliseconds() )
          validatedStarts++;
        else
          valid = false;
      }
      if ( requiredLink != null && start != null && state.m_enteredStart != null
          && required.toSerialMilliseconds() > start.toSerialMilliseconds() )
        issues.put( state.m_task, new LeadIssue( requiredLink, requiredBoundary, required, true ) );
      else if ( requiredLink != null )
        issues.putIfAbsent( state.m_task, new LeadIssue( requiredLink, requiredBoundary, required, false ) );
      else if ( start == null && observedLink != null )
        issues.putIfAbsent( state.m_task, new LeadIssue( observedLink, observedBoundary, null, false ) );

      // fixed inputs participate at their entered start in every trial
      if ( state.m_enteredStart == null )
      {
        if ( required.toSerialMilliseconds() > floor.toSerialMilliseconds() )
          shifted.put( state.m_taskNumber, required );
        if ( latest.toSerialMilliseconds() > floor.toSerialMilliseconds() )
          boundaries.put( state.m_taskNumber, latest );
      }
    }
    return new LeadTrial( valid, validatedStarts, shifted, boundaries, issues );
  }

  /**************************************** leadBoundary *****************************************/
  private DateTime leadBoundary( Dependency link )
  {
    // FS uses the rounded finish and SS uses only a validated start from this allocation run
    TaskState predecessor = m_statesByTask.get( link.task );
    if ( predecessor.m_timing == null )
      return null;
    if ( !link.type.usesPredecessorStart() )
      return predecessor.m_timing.getRoundedEnd();
    return predecessor.m_startValidated ? predecessor.m_timing.getStart() : null;
  }

  /*************************************** retainLeadIssue ***************************************/
  private void retainLeadIssue( TaskState state, LeadIssue issue )
  {
    // keep the observed date and shifted bound from the same trial, even when its allocations were rejected
    if ( issue == null )
    {
      Dependency link = state.m_resourceLeads.getFirst();
      issue = new LeadIssue( link, leadBoundary( link ), null, false );
    }
    TaskState predecessor = m_statesByTask.get( issue.link().task );
    String link = dependencyLinkText( issue.link() );
    if ( issue.boundary() == null )
      state.m_failure = waitingFor( predecessor, issue.link() );
    else if ( issue.fixedConflict() )
      state.m_failure = new TaskFailure(
          "Task " + state.m_taskNumber + ": Start is fixed at " + warningDate( state.m_enteredStart ) + ". Link " + link
              + " needs " + warningDate( issue.requiredStart() ) + " or later. Move the start or edit the link." );
    else
      state.m_failure = new TaskFailure( "Task " + state.m_taskNumber + ": Could not verify the overlap with "
          + taskLabel( predecessor ) + ". Check link " + link + "." );
    setTiming( state, state.m_enteredStart, state.m_enteredFinish, null );
  }

  /************************************* calculateTaskTiming *************************************/
  private void calculateTaskTiming( TaskState state, DateTime limit, boolean startOnly )
  {
    // preserve fixed inputs on failure and retain calculated dates only after validation
    DateTime start = state.m_enteredStart;
    DateTime normalFinish = state.m_enteredFinish;
    DateTime finish = null;
    DateTime cutoffWorkEnd = null;
    try
    {
      DateTime floor = calculateTaskStart( state, limit );
      var finishIssue = m_summaryProfile == null ? null : m_summaryProfile.m_finishBlocked.get( state.m_task );
      if ( finishIssue != null )
      {
        start = floor;
        state.m_startValidated = state.m_enteredStart != null;
        throw new SummaryBlockFailure( finishIssue );
      }
      if ( state.m_enteredStart == null && state.m_finishDependencies != null )
      {
        // keep the start private until the finish constraints validate the complete window
        FinishBound bound = calculateFinishBound( state, floor, limit );
        if ( bound != null )
        {
          calculateFinishConstrainedTiming( state, floor, bound, limit );
          return;
        }
      }

      // a fixed or unconstrained start is available even if its ordinary finish fails
      start = floor;
      state.m_startValidated = true;
      if ( !startOnly )
      {
        normalFinish = calculateNormalFinish( state, start, limit );
        DateTime roundedFinish;
        try
        {
          roundedFinish = calculateRoundedFinish( state, normalFinish, limit );
        }
        catch ( TaskFailure | ArithmeticException failure )
        {
          // a cutoff during rounding can retain the known productive interval
          cutoffWorkEnd = normalFinish;
          throw failure;
        }

        if ( state.m_enteredStart != null && state.m_finishDependencies != null )
        {
          FinishBound bound = calculateFinishBound( state, start, limit );
          if ( bound != null && roundedFinish.toSerialMilliseconds() < bound.date().toSerialMilliseconds() )
            throw new TaskFailure( "Task " + state.m_taskNumber + ": Finish " + warningDate( roundedFinish )
                + " is before " + warningDate( bound.date() ) + ", the earliest finish for link "
                + dependencyLinkText( bound.dependency() ) + ". Change the dates or link." );
        }
        finish = roundedFinish;
      }
    }
    catch ( DurationCutoff failure )
    {
      cutoffWorkEnd = limit;
      state.m_failure = failure;
    }
    catch ( TaskFailure failure )
    {
      state.m_failure = failure;
    }
    catch ( ArithmeticException failure )
    {
      state.m_failure = new TaskFailure(
          "Task " + state.m_taskNumber + ": Date is out of range. Check the dates and duration.", failure );
    }

    stageDatesAndReservation( state, start, normalFinish, finish, cutoffWorkEnd, limit );
  }

  /************************************* stageDatesAndReservation ********************************/
  private void stageDatesAndReservation( TaskState state, DateTime start, DateTime normalFinish, DateTime finish,
      DateTime cutoffWorkEnd, DateTime limit )
  {
    // decide once whether validated timing or a known cutoff can reserve capacity
    DateTime workEnd = finish == null ? cutoffWorkEnd : normalFinish;
    if ( finish == null && workEnd != null && state.m_enteredStart != null && state.m_finishDependencies != null )
    {
      // a cutoff can retain known work only while its predecessor boundaries are available
      try
      {
        for ( Dependency dependency : state.m_finishDependencies )
          validatedDependencySource( m_statesByTask.get( dependency.task ), dependency, null );
      }
      catch ( TaskFailure failure )
      {
        state.m_failure = failure;
        workEnd = null;
      }
    }

    if ( m_hasFixedWork )
      state.m_workEnd = workEnd;
    else if ( workEnd != null && state.m_resourceSearches > 0 )
    {
      // the horizon clips reservations; only normal completion or availability can prove all work was measured
      long release = ( finish == null ? limit : finish ).toSerialMilliseconds();
      long possibleWorkEnd = normalFinish == null ? Long.MAX_VALUE : normalFinish.toSerialMilliseconds();
      state.m_reservationWindow = new ReservationWindow( start.toSerialMilliseconds(), workEnd.toSerialMilliseconds(),
          release, possibleWorkEnd );
    }

    setTiming( state, start, normalFinish, finish );
  }

  /******************************************* setTiming ******************************************/
  private static void setTiming( TaskState state, DateTime start, DateTime normalFinish, DateTime finish )
  {
    // retain the available boundaries and explain missing or invalid dates
    String problem = state.m_failure == null ? null : state.m_failure.getMessage();
    state.m_timing = new TaskTiming( start, normalFinish, state.m_startValidated ? null : problem, problem, finish );
  }

  /************************************* calculateTaskResult *************************************/
  private TaskResult calculateTaskResult( TaskState state )
  {
    // combine staged timing with any measurable duration, work and warnings
    DateTime start = state.m_timing.getStart();
    DateTime normalFinish = state.m_timing.getEnd();
    DateTime finish = state.m_timing.getRoundedEnd();
    Unit unit = state.getCalculatedDurationUnit();
    Double duration = null;
    if ( state.m_startValidated && finish != null )
      try
      {
        duration = switch ( unit )
        {
          case SECONDS -> m_calendar.workingMillisBetween( start, finish ) / 1_000.0;
          case MINUTES -> m_calendar.workingMillisBetween( start, finish ) / 60_000.0;
          case HOURS -> m_calendar.workingMillisBetween( start, finish ) / 3_600_000.0;
          case DAYS -> m_calendar.equivalentDaysBetween( start, finish );
          case WEEKS -> ( finish.toSerialMilliseconds() - start.toSerialMilliseconds() )
              / ( 7.0 * Time.MILLIS_PER_DAY );
          case MONTHS -> ElapsedDateShift.monthsBetween( start, finish );
          case YEARS -> ElapsedDateShift.monthsBetween( start, finish ) / 12.0;
        };
      }
      catch ( TaskFailure failure )
      {
        // keep completed dates and warnings when only the duration measurement ran out of visits
        state.m_failure = failure;
      }

    // assignment absence or zero capacity establishes zero even if task dates are unavailable
    Double workMillis = 0.0;
    Double workDays = 0.0;
    if ( state.m_resourceSearches > 0 )
    {
      var rows = m_allocations.getAllocations( state.m_task );
      state.m_hasAllocationRows = rows.size() > 0;
      if ( state.m_measuredResources < state.m_resourceSearches && !state.m_hasAllocationRows )
      {
        workMillis = null;
        workDays = null;
      }
      else
      {
        // add every measured credit for this task in the same order regardless of assignment entry order
        var total = new WorkTotal();
        for ( int row = 0; row < rows.size(); row++ )
          total.add( rows.getWorkMillis( row ), rows.getWorkDays( row ) );
        workMillis = total.getMillis();
        workDays = total.getDays();
      }
    }
    var values = new TaskCalculatedValues( duration, duration == null ? null : unit, workMillis, workDays );

    // warn only when an assignment was entered and its work has been fully measured
    boolean hasAssignment = state.m_task.getValue( Task.FIELD.Resources.ordinal() ) != null;
    Double workForWarnings = hasAssignment && state.m_measuredResources == state.m_resourceSearches ? workMillis : null;
    return new TaskResult( state.m_timing, values, TaskResult.calculateWarnings( state.m_startValidated ? start : null,
        normalFinish, finish, state.m_deadline, workForWarnings ) );
  }

  /**************************************** stageAllocations **************************************/
  private AllocationStore stageAllocations()
  {
    // measure each independent resource and finalise all interval rows once
    var builder = createAllocationBuilder();
    for ( NamedResource resource : m_namedResources )
      try
      {
        calculateResourceWork( resource, builder );
      }
      catch ( TaskFailure failure )
      {
        // a work limit leaves the builder's measured intervals intact; later windows can still prove zero work
      }
    return builder.build();
  }

  /************************************ stageGroupAllocations ************************************/
  private AllocationStore stageGroupAllocations()
  {
    // allocate across calendars on a common timeline after task dates have been calculated
    var builder = createAllocationBuilder();
    var events = new ArrayList<ResourceEvent>();
    for ( NamedResource named : m_namedResources )
    {
      var resource = new TimelineResource( named );
      for ( NamedAssignment assignment : named.assignments() )
        assignment.m_timelineResource = resource;
      addResourceEvents( named, events );
    }
    events.sort( Comparator.comparingLong( ResourceEvent::instant ) );

    var active = new LinkedHashSet<TimelineResource>();
    var eligible = new TreeSet<>( STATE_ORDER );
    int index = 0;
    long instant = events.isEmpty() ? 0 : events.getFirst().instant();
    try
    {
      while ( index < events.size() )
      {
        // batch task changes before looking at capacity; holds use the preceding interval's grants
        while ( index < events.size() && events.get( index ).instant() == instant )
        {
          ResourceEvent event = events.get( index++ );
          NamedAssignment assignment = event.assignment();
          TimelineResource resource = assignment.m_timelineResource;
          switch ( event.change() )
          {
            case START -> resource.m_working.add( assignment );
            case HOLD -> {
              resource.m_working.remove( assignment );
              assignment.m_task.m_measuredResources++;
              if ( resource.m_workingDay != null && assignment.hasGrant() )
                resource.m_held.add( assignment );
            }
            case RELEASE, CUTOFF -> {
              if ( resource.m_working.remove( assignment ) && event.change() == ResourceChange.RELEASE )
                assignment.m_task.m_measuredResources++;
              resource.m_held.remove( assignment );
            }
          }
          if ( resource.m_working.isEmpty() && resource.m_held.isEmpty() )
            active.remove( resource );
          else
            active.add( resource );
        }
        if ( index == events.size() )
          break;

        long next = events.get( index ).instant();
        allocateCoordinatedCapacity( active, eligible, instant );
        for ( TimelineResource resource : active )
          next = Math.min( next, resource.m_nextBoundary );

        // admit the credit calculations and clipped rows before writing any part of the interval
        int clipped = 0;
        for ( TimelineResource resource : active )
          if ( resource.m_workingDay != null )
          {
            for ( NamedAssignment hold : resource.m_held )
              hold.m_exactAllocation.reserveWork( ExactFraction.ONE, m_workBudget::reserveIntervalWork );
            for ( NamedAssignment assignment : resource.m_working )
              if ( assignment.hasGrant() )
              {
                assignment.m_exactAllocation.reserveWork( ExactFraction.ONE, m_workBudget::reserveIntervalWork );
                if ( next - instant > 1 && assignment.m_task.isClippedFinish( next ) )
                  clipped++;
              }
          }
        m_workBudget.reserveIntervalWork( clipped );
        for ( TimelineResource resource : active )
          resource.recordInterval( builder, instant, next );
        instant = next;
      }
    }
    catch ( TaskFailure failure )
    {
      // preserve the complete intervals measured before the shared workload limit
    }
    return builder.build();
  }

  /******************************* allocateCoordinatedCapacity **********************************/
  private void allocateCoordinatedCapacity( Set<TimelineResource> active, Set<TaskState> eligible, long instant )
  {
    // deduct holds and reserve each protected task's entire grant before ranking other tasks
    eligible.clear();
    for ( var resource : active )
    {
      resource.updateAvailability( instant );
      m_workBudget.reserveIntervalWork( resource.m_working.size() + resource.m_held.size() );
      resource.m_exactRemaining = resource.m_workingDay == null ? ExactFraction.ZERO
          : ExactFraction.of( resource.m_resource.capacity100(), 100 );
      if ( resource.m_workingDay != null )
        for ( NamedAssignment assignment : resource.m_held )
          deductExactGrant( assignment );

      for ( NamedAssignment assignment : resource.m_working )
        if ( assignment.m_task.m_protectedGrant == instant )
          deductExactGrant( assignment );
        else
          assignment.m_exactAllocation = ExactFraction.ZERO;

      if ( !resource.m_exactRemaining.isZero() )
        for ( NamedAssignment assignment : resource.m_working )
          if ( assignment.m_task.m_protectedGrant != instant && assignment.canWorkOn( resource.m_workingDay ) )
            eligible.add( assignment.m_task );
    }

    // give each task one turn over all its physical matches using the same overlapping-request policy
    for ( TaskState task : eligible )
    {
      var assignments = task.m_timelineAssignments;
      m_workBudget.reserveIntervalWork( assignments.size() );
      var allocator = task.m_groupAllocator;
      var available = new ExactFraction[assignments.size()];
      for ( NamedAssignment assignment : assignments )
      {
        TimelineResource resource = assignment.m_timelineResource;
        ExactFraction capacity = ExactFraction.ZERO;
        if ( assignment.canWorkOn( resource.m_workingDay ) && resource.m_working.contains( assignment ) )
        {
          capacity = resource.m_exactRemaining;
          if ( allocator == null )
          {
            ExactFraction cap = ExactFraction.of( assignment.m_cap100, 100 );
            capacity.reserveWork( cap, m_workBudget::reserveIntervalWork );
            capacity = capacity.min( cap );
          }
        }
        available[assignment.m_groupIndex] = capacity;
      }
      ExactFraction[] grants = allocator == null ? available
          : allocator.allocateExact( available, m_workBudget::reserveIntervalWork );
      for ( NamedAssignment assignment : assignments )
      {
        ExactFraction grant = grants[assignment.m_groupIndex];
        if ( !grant.isZero() )
        {
          assignment.m_exactAllocation = grant;
          deductExactGrant( assignment );
        }
      }
    }
  }

  /************************************** deductExactGrant **************************************/
  private void deductExactGrant( NamedAssignment assignment )
  {
    // keep held and protected capacity out of contention without creating a second physical grant
    TimelineResource resource = assignment.m_timelineResource;
    ExactFraction grant = assignment.m_exactAllocation;
    if ( !grant.isZero() && !resource.m_exactRemaining.isZero() )
    {
      resource.m_exactRemaining.reserveWork( grant, m_workBudget::reserveIntervalWork );
      resource.m_exactRemaining = resource.m_exactRemaining.subtract( grant.min( resource.m_exactRemaining ) );
    }
  }

  /************************************* createAllocationBuilder *********************************/
  private AllocationStore.Builder createAllocationBuilder()
  {
    // capture plan order for both allocation participant tables
    List<Task> tasks = m_orderedTasks.stream().filter( state -> state.m_resourceSearches > 0 )
        .sorted( Comparator.comparingInt( state -> state.m_taskNumber ) ).map( state -> state.m_task ).toList();
    var resources = new ArrayList<Resource>( m_namedResources.size() + 1 );
    resources.add( m_unassigned );
    for ( NamedResource resource : m_namedResources )
      resources.add( resource.resource() );

    return new AllocationStore.Builder( tasks, resources );
  }

  /************************************** addResourceEvents **************************************/
  private void addResourceEvents( NamedResource resource, List<ResourceEvent> events )
  {
    // translate only admitted reservations into events, clipped to this resource's availability
    for ( NamedAssignment assignment : resource.assignments() )
    {
      TaskState state = assignment.m_task;
      ReservationWindow window = state.m_reservationWindow;
      if ( window == null )
        continue;

      long first = Math.max( window.start(), resource.start() );
      long workEnd = window.workEnd();
      long productiveEnd = Math.min( window.possibleWorkEnd(), resource.end() );
      long release = Math.min( window.release(), resource.end() );
      if ( first >= Math.min( workEnd, release ) )
      {
        // milestones and non-intersecting availability have a known zero work contribution
        if ( first >= productiveEnd )
          state.m_measuredResources++;
        continue;
      }

      events.add( new ResourceEvent( first, assignment, ResourceChange.START ) );
      if ( workEnd < release )
        events.add( new ResourceEvent( workEnd, assignment, ResourceChange.HOLD ) );
      events.add( new ResourceEvent( release, assignment,
          release >= productiveEnd ? ResourceChange.RELEASE : ResourceChange.CUTOFF ) );
    }
  }

  /************************************ calculateResourceWork ************************************/
  private void calculateResourceWork( NamedResource resource, AllocationStore.Builder builder )
  {
    // share one physical resource across all validated task windows, including bounded partial work
    var events = new ArrayList<ResourceEvent>();
    addResourceEvents( resource, events );

    // apply simultaneous changes together; a rounding hold uses the allocation immediately before the boundary
    events.sort( Comparator.comparingLong( ResourceEvent::instant ) );
    var working = new TreeSet<>( ASSIGNMENT_ORDER );
    var held = new TreeSet<>( ASSIGNMENT_ORDER );
    boolean workingAtEnd = false;
    int index = 0;
    while ( index < events.size() )
    {
      long instant = events.get( index ).instant();
      do
      {
        ResourceEvent event = events.get( index++ );
        NamedAssignment assignment = event.assignment();
        switch ( event.change() )
        {
          case START -> working.add( assignment );
          case HOLD -> {
            working.remove( assignment );
            assignment.m_task.m_measuredResources++;
            if ( workingAtEnd && assignment.m_allocation100 > 0 )
              held.add( assignment );
          }
          case RELEASE, CUTOFF -> {
            if ( working.remove( assignment ) && event.change() == ResourceChange.RELEASE )
              assignment.m_task.m_measuredResources++;
            held.remove( assignment );
          }
        }
      }
      while ( index < events.size() && events.get( index ).instant() == instant );

      workingAtEnd = index < events.size() && ( !working.isEmpty() || !held.isEmpty() )
          && recordResourceWork( resource, instant, events.get( index ).instant(), working, held, builder );
    }
  }

  /************************************** recordResourceWork *************************************/
  private boolean recordResourceWork( NamedResource resource, long first, long last, TreeSet<NamedAssignment> working,
      TreeSet<NamedAssignment> held, AllocationStore.Builder builder )
  {
    // protect existing holds, then assign residual capacity in priority and task-number order
    int remaining = resource.capacity100();
    int occupied = held.size();
    for ( NamedAssignment assignment : held )
      remaining -= Math.min( remaining, assignment.m_allocation100 );
    for ( NamedAssignment assignment : working )
    {
      assignment.m_allocation100 = Math.min( remaining, assignment.m_cap100 );
      if ( assignment.m_allocation100 > 0 )
        occupied++;
      remaining -= assignment.m_allocation100;
    }
    if ( occupied == 0 )
      return false;

    // the ranked quantities are constant throughout each working period in this segment
    boolean workingAtEnd = false;
    while ( first < last )
    {
      DateTime position = DateTime.ofSerialMilliseconds( first );
      long midnight = (long) position.getEpochDay() * Time.MILLIS_PER_DAY;
      long dayEnd = Math.min( last, midnight + Time.MILLIS_PER_DAY );
      DayType day = m_countCalendarWork ? visitCalendarDate( resource.calendar(), position.getDate() )
          : resource.calendar().getDayType( position.getDate() );
      for ( WorkPeriod period : day.getWorkPeriods() )
      {
        long start = Math.max( first, midnight + period.getStart().toMillisecondsOfDay() );
        long end = Math.min( dayEnd, midnight + period.getEnd().toMillisecondsOfDay() );
        if ( start >= end )
          continue;
        workingAtEnd = end == last;
        // admit the whole simultaneous measurement before writing any of its intervals
        if ( m_countCalendarWork )
        {
          int intervalWork = occupied;
          if ( workingAtEnd && end - start > 1 )
            for ( NamedAssignment assignment : working )
            {
              if ( assignment.m_allocation100 == 0 )
                break;
              if ( assignment.m_task.isClippedFinish( end ) )
                intervalWork++;
            }
          m_workBudget.reserveIntervalWork( intervalWork );
        }

        // record only occupied working time; a rounding hold carries no work credit
        for ( NamedAssignment assignment : held )
          assignment.recordHold( builder, resource, day, start, end );
        for ( NamedAssignment assignment : working )
        {
          // later ranked tasks also have zero allocation once the remaining capacity is spent
          if ( assignment.m_allocation100 == 0 )
            break;
          assignment.recordWork( builder, resource, day, start, end,
              workingAtEnd && assignment.m_task.isClippedFinish( end ) );
        }
      }
      first = dayEnd;
    }
    return workingAtEnd;
  }

  /**************************************** stagePlanResults *************************************/
  StagedResults<TaskResult> stagePlanResults( AdmittedCalculation<TaskResult> admission )
  {
    // verify linked summary boundaries privately before publishing the selected pass
    if ( m_summaryLinks != null )
    {
      if ( m_admission != admission )
        throw new IllegalStateException( "Date calculation is no longer admitted" );
      m_admission = null;
      m_calculationStarted = true;
      return stageSummaryLinks( admission.m_limit );
    }

    // stage leaf results, then roll up the project and summaries in the same admitted attempt
    var staged = admission.calculate();
    var results = new IdentityHashMap<>( staged.results() );
    // keep the ordinary result as the fallback for optional contention repair
    if ( staged.firstFailure() != null && m_hasFixedWork && m_summaryProfile == null
        && m_workBudget.getStopReason() == null )
      m_allocations = new ContentionRepair().repair( admission.m_limit, results, staged.allocations() );

    IllegalArgumentException firstFailure = null;
    for ( TaskState state : m_orderedTasks )
    {
      m_summaries.addLeaf( state.m_taskNumber, results.get( state.m_task ),
          state.m_measuredResources == state.m_resourceSearches, state.m_hasAllocationRows );
      if ( firstFailure == null )
        firstFailure = state.m_failure;
    }
    firstFailure = m_summaries.appendResults( results, firstFailure, m_orderedTasks.isEmpty(), admission.m_limit,
        m_calendar, m_summaryProfile );
    return new StagedResults<>( Collections.unmodifiableMap( results ), firstFailure, m_allocations );
  }

  // one verified single-task postponement and the resulting calculated values for its component
  private record ContentionReplay( Map<Task, TaskState> states, AllocationStore allocations,
      Map<Task, TaskResult> results, long delay )
  {
  }

  // uses the remaining replay allowance to try ordinary lower-ranked work later
  private final class ContentionRepair
  {
    private final ScheduleWorkBudget m_budget = m_workBudget.forkRemaining(); // optional trials preserve the ordinary result on a stop

    /******************************************** repair *******************************************/
    private AllocationStore repair( DateTime limit, Map<Task, TaskResult> results, AllocationStore fallback )
    {
      // trace the conflicts once and skip all roots with a proven capacity shortfall
      var diagnostics = new LatestDateDiagnostics();
      var dates = new IdentityHashMap<TaskState, LatestDates>();
      var shortfalls = new IdentityHashMap<Task, String>();
      for ( TaskState state : m_orderedTasks )
      {
        if ( state.m_failure == null || state.m_failure.m_kind != FailureKind.FIXED_START_CONFLICT )
          continue;

        try
        {
          LatestDates traced = diagnostics.trace( state );
          if ( traced.shortfall() != null )
            shortfalls.put( state.m_task, traced.shortfall() );
          else
            dates.put( state, traced );
        }
        catch ( TaskFailure exhausted )
        {
          break;
        }
        catch ( ArithmeticException overflow )
        {
          // a trace outside the stored range supplies no candidate or proof for this conflict
        }
      }
      if ( dates.isEmpty() )
      {
        shortfalls.forEach( ( task, detail ) -> explain( results, task, detail ) );
        return fallback;
      }

      // recover the selected ordinary trial and its spent replay slots for each connected set
      var ordinary = new IdentityHashMap<Task, LeadComponent>();
      for ( LeadComponent component : m_leadComponents )
        ordinary.put( component.m_tasks.getFirst().m_task, component );

      var replacements = new IdentityHashMap<Task, TaskState>();
      var allocations = new ArrayList<AllocationStore>();
      for ( LeadComponent component : findLeadComponents( dates.keySet() ) )
      {
        var roots = component.m_tasks.stream().filter( dates::containsKey ).toList();
        if ( roots.isEmpty() || m_budget.getStopReason() != null )
          continue;

        LeadComponent previous = ordinary.get( component.m_tasks.getFirst().m_task );
        int spent = previous == null ? 0 : previous.m_triedReplays.size();
        int allowance = Math.min( MAX_CONTENTION_TRIALS, 2 * MAX_LEAD_TRIALS - spent );
        if ( allowance == 0 )
          continue;

        ReplayCandidate base = previous == null || previous.m_selected == null ? new ReplayCandidate( null, Set.of() )
            : previous.m_selected.candidate();
        var candidates = new LinkedHashSet<Postponement>();
        try
        {
          for ( TaskState root : roots )
            findCandidates( component, dates.get( root ), fallback, limit, allowance, candidates );
        }
        catch ( TaskFailure exhausted )
        {
          break;
        }

        ContentionReplay best = null;
        for ( Postponement postponement : candidates )
        {
          if ( m_budget.getStopReason() != null )
            break;
          var candidate = new ReplayCandidate( base.profile(), base.bookings(), postponement );
          ContentionReplay trial = replay( component, roots, candidate, limit, results );
          if ( trial != null && ( best == null || trial.delay() < best.delay() ) )
            best = trial;
        }
        if ( best != null )
        {
          replacements.putAll( best.states() );
          allocations.add( best.allocations() );
          results.putAll( best.results() );
        }
        if ( !candidates.isEmpty() )
          for ( TaskState root : roots )
            explain( results, root.m_task, "Could not schedule around other bookings. Review the overlapping tasks." );
      }

      // restore conclusive evidence after publishing any improved timeline in the same component
      shortfalls.forEach( ( task, detail ) -> explain( results, task, detail ) );
      return mergeReplayResults( replacements, allocations, fallback );
    }

    /********************************************* explain *****************************************/
    private void explain( Map<Task, TaskResult> results, Task task, String detail )
    {
      // augment the retained fixed-start explanation without altering dates, warnings or work
      TaskResult result = results.get( task );
      TaskTiming timing = result.timing();
      if ( timing.getStartStatus() == null )
        return;

      String reason = timing.getStartStatus() + "\n" + detail;
      var explained = new TaskTiming( timing.getStart(), timing.getEnd(), reason, reason, timing.getRoundedEnd() );
      results.put( task, new TaskResult( explained, result.values(), result.warnings() ) );
    }

    /**************************************** findCandidates ***************************************/
    private void findCandidates( LeadComponent component, LatestDates dates, AllocationStore fallback, DateTime limit,
        int allowance, Set<Postponement> candidates )
    {
      // find lower-ranked work whose retained allocation or rounding hold overlaps a missed work window
      for ( TaskState needed : component.m_tasks )
      {
        if ( candidates.size() == allowance )
          return;
        if ( !needed.hasPositiveWorkTarget() || needed.m_fixedWork.emptyBasis() || needed.m_candidateStart == null
            || needed.m_timelineAssignments == null )
          continue;

        LatestBound finish = dates.finishes().get( needed );
        LatestBound start = dates.starts().get( needed );
        DateTime startBy = start == null ? null : start.date();
        DateTime from = needed.m_candidateStart;
        DateTime until = null;
        if ( finish != null && laterOrMissing( needed.m_timing.getRoundedEnd(), finish.date() ) )
          until = EndRounding.latestNormalFinish( finish.date(), from, needed.m_rounding );
        if ( startBy != null && laterOrMissing( needed.m_startValidated ? needed.m_timing.getStart() : null, startBy )
            && startBy.toSerialMilliseconds() < limit.toSerialMilliseconds() )
        {
          DateTime afterStart = startBy.plusMilliseconds( 1 );
          if ( until == null || afterStart.toSerialMilliseconds() > until.toSerialMilliseconds() )
            until = afterStart;
        }
        if ( until == null || until.toSerialMilliseconds() <= from.toSerialMilliseconds() )
          continue;

        for ( NamedAssignment assignment : needed.m_timelineAssignments )
        {
          var rows = fallback.getAllocations( assignment.m_timelineResource.m_resource.resource() );
          for ( int row = 0; row < rows.size(); row++ )
          {
            if ( candidates.size() == allowance )
              return;
            m_budget.reserveIntervalWork( 1 );
            if ( rows.getStartMillis( row ) >= until.toSerialMilliseconds()
                || rows.getEndMillis( row ) <= from.toSerialMilliseconds() )
              continue;
            TaskState blocker = m_statesByTask.get( rows.getTask( row ) );
            if ( blocker == null || STATE_ORDER.compare( blocker, needed ) <= 0 || blocker.m_enteredStart != null
                || !blocker.hasPositiveWorkTarget() || blocker.m_earlyStart || blocker.m_resourceLeads != null
                || blocker.m_deferredFinishLinks != null || blocker.m_timing.getRoundedEnd() == null )
              continue;

            // try yielding at the contender's eligibility, then clearing its whole necessary work window
            for ( DateTime floor : List.of( from, until ) )
              if ( candidates.size() < allowance
                  && blocker.m_timing.getStart().toSerialMilliseconds() < floor.toSerialMilliseconds() )
                candidates.add( new Postponement( blocker, floor ) );
          }
        }
      }
    }

    /********************************************** replay *****************************************/
    private ContentionReplay replay( LeadComponent component, List<TaskState> roots, ReplayCandidate candidate,
        DateTime limit, Map<Task, TaskResult> baseline )
    {
      // use the original priority comparator and validate all speculative links against the trial itself
      TaskState blocker = candidate.postponement().blocker();
      m_contentionTrialCount++;
      try
      {
        var trial = new TaskDateCalculation( TaskDateCalculation.this, component, candidate, m_budget );
        AllocationStore measured = trial.new SharedTimeline( limit ).calculate();
        if ( m_budget.getStopReason() != null || roots.stream()
            .noneMatch( root -> trial.m_statesByTask.get( root.m_task ).m_timing.getRoundedEnd() != null ) )
          return null;
        if ( !candidate.bookings().isEmpty() && !trial
            .verifyDeferredFinishes( limit, new IdentityHashMap<>(), new LinkedHashMap<>(), new LinkedHashMap<>() )
            .isEmpty() )
          return null;
        if ( !trial.evaluateLeadTrial( trial.m_leadSuccessors ).valid() )
          return null;

        // compare against the ordinary component and retain only a fully verified set of results
        trial.m_allocations = measured;
        var results = new IdentityHashMap<Task, TaskResult>();
        for ( TaskState state : trial.m_orderedTasks )
        {
          m_budget.reserveIntervalWork( 1 );
          TaskResult result = trial.calculateTaskResult( state );
          if ( m_budget.getStopReason() != null
              || !preservesResult( baseline.get( state.m_task ), result, STATE_ORDER.compare( state, blocker ) < 0 ) )
            return null;

          results.put( state.m_task, result );
        }
        long delay = trial.m_statesByTask.get( blocker.m_task ).m_timing.getStart().toSerialMilliseconds()
            - blocker.m_timing.getStart().toSerialMilliseconds();
        return new ContentionReplay( trial.m_statesByTask, measured, results, delay );
      }
      catch ( TaskFailure | ArithmeticException failure )
      {
        // retain the ordinary result if an optional candidate exceeds the budget or date range
        return null;
      }
    }

    /****************************************** preservesResult ************************************/
    private boolean preservesResult( TaskResult before, TaskResult after, boolean higherRank )
    {
      // preserve every verified boundary and protect earlier-ranked tasks against delays or lost credit
      TaskTiming old = before.timing();
      TaskTiming candidate = after.timing();
      DateTime oldStart = old.getStartStatus() == null ? old.getStart() : null;
      DateTime newStart = candidate.getStartStatus() == null ? candidate.getStart() : null;
      DateTime oldEnd = oldStart == null ? null : old.getEnd();
      DateTime newEnd = newStart == null ? null : candidate.getEnd();
      if ( oldStart != null && newStart == null || oldEnd != null && newEnd == null
          || old.getRoundedEnd() != null && candidate.getRoundedEnd() == null )
        return false;
      return !higherRank || ( oldStart == null || !laterOrMissing( newStart, oldStart ) )
          && ( oldEnd == null || !laterOrMissing( newEnd, oldEnd ) )
          && ( old.getRoundedEnd() == null || !laterOrMissing( candidate.getRoundedEnd(), old.getRoundedEnd() ) )
          && retainsCredit( before.values().getWorkMillis(), after.values().getWorkMillis() )
          && retainsCredit( before.values().getWorkDays(), after.values().getWorkDays() );
    }

    /******************************************** retainsCredit ************************************/
    private boolean retainsCredit( Double before, Double after )
    {
      // tolerate a final-precision difference from summing the same work in different intervals
      return before == null || after != null && after >= Math.nextDown( before );
    }
  }

  /******************************************* laterOrMissing ************************************/
  private static boolean laterOrMissing( DateTime actual, DateTime bound )
  {
    // report a missed boundary when it is unavailable or later than the allowed instant
    return actual == null || actual.toSerialMilliseconds() > bound.toSerialMilliseconds();
  }

  // upper bound on a task date, with the dependency path back to the fixed start
  private record LatestBound( DateTime date, int successor, Dependency link, LatestBound next )
  {
  }

  // latest dates traced back from one fixed start, and any conclusive shortage
  private record LatestDates( Map<TaskState, LatestBound> starts, Map<TaskState, LatestBound> finishes,
      String shortfall )
  {
  }

  // traces necessary latest dates without changing the selected timeline or sharing its budget
  private final class LatestDateDiagnostics
  {
    private final ScheduleWorkBudget m_budget   = new ScheduleWorkBudget( MAX_CALENDAR_WORK ); // optional diagnostic work
    private final WorkingCalendar    m_calendar = date -> day( m_projectCalendar, date );      // diagnostic project calendar

    /******************************************** trace ********************************************/
    private LatestDates trace( TaskState fixed )
    {
      // propagate the tightest start and rounded finish bounds per leaf for this fixed date
      var starts = new IdentityHashMap<TaskState, LatestBound>();
      var finishes = new IdentityHashMap<TaskState, LatestBound>();
      starts.put( fixed, new LatestBound( fixed.m_enteredStart, 0, null, null ) );
      for ( TaskState state : m_orderedTasks.reversed() )
      {
        m_budget.reserveIntervalWork( 1 );
        LatestBound startBound = starts.get( state );
        DateTime latestStart = startBound == null ? null : startBound.date();
        LatestBound latestFinish = finishes.get( state );
        if ( latestFinish != null )
        {
          if ( state.hasPositiveWorkTarget() )
          {
            String detail = capacityShortfall( state, latestFinish );
            if ( detail != null )
              return new LatestDates( starts, finishes, detail );
          }
          else if ( state.m_duration != null && state.m_durationMillis >= 0 )
          {
            DateTime fromFinish = latestWorkingStart( state, latestFinish.date() );
            if ( fromFinish != null
                && ( latestStart == null || fromFinish.toSerialMilliseconds() < latestStart.toSerialMilliseconds() ) )
            {
              // upstream links inherit the path that imposed the tighter finish
              latestStart = fromFinish;
              startBound = latestFinish;
            }
          }
        }
        if ( latestStart == null || state.m_predecessors == null )
          continue;

        m_budget.reserveIntervalWork( state.m_predecessors.length );
        for ( Dependency link : state.m_predecessors )
        {
          if ( !DependencyBounds.supportsLatestDate( link ) )
            continue;
          TaskState source = m_statesByTask.get( link.task );
          DateTime floor = source.m_enteredStart == null ? m_planStart : source.m_enteredStart;
          DateTime date = DependencyBounds.latestPredecessorDate( link, latestStart, floor, m_calendar );
          if ( date == null )
            continue;
          var bounds = link.type.usesPredecessorStart() ? starts : finishes;
          LatestBound previous = bounds.get( source );
          if ( previous == null || date.toSerialMilliseconds() < previous.date().toSerialMilliseconds() )
            bounds.put( source, new LatestBound( date, state.m_taskNumber, link, startBound ) );
        }
      }
      return new LatestDates( starts, finishes, null );
    }

    /*************************************** latestWorkingStart ************************************/
    private DateTime latestWorkingStart( TaskState state, DateTime latestFinish )
    {
      // undo finish rounding before reversing the duration, and check the same forward duration
      DateTime floor = state.m_enteredStart == null ? m_planStart : state.m_enteredStart;
      DateTime normal = EndRounding.latestNormalFinish( latestFinish, floor, state.m_rounding );
      if ( normal == null )
        return null;
      DateTime start = m_calendar.advanceWorkingMillis( normal, state.m_durationMillis, Direction.BACKWARD, floor );
      if ( start == null
          || m_calendar.advanceWorkingMillis( start, state.m_durationMillis, Direction.FORWARD, normal ) == null )
        return null;
      return start;
    }

    /**************************************** capacityShortfall ************************************/
    private String capacityShortfall( TaskState state, LatestBound bound )
    {
      // prove shortfall only for time-based work with an independently prepared single-resource cap
      if ( state.usesResourceDays() || state.m_resourceSearches != 1 || state.m_groupAllocator != null )
        return null;
      NamedAssignment assignment = state.m_timelineAssignments.getFirst();
      NamedResource resource = assignment.m_timelineResource.m_resource;
      DateTime earliest = independentStartFloor( state );
      long from = Math.max( earliest.toSerialMilliseconds(), resource.start() );
      DateTime normal = EndRounding.latestNormalFinish( bound.date(), DateTime.MIN_VALUE, state.m_rounding );
      long until = normal == null ? from : Math.min( normal.toSerialMilliseconds(), resource.end() );

      // give the task every working millisecond allowed by its cap and availability, ignoring contention and holds
      WorkingCalendar resourceCalendar = date -> day( resource.calendar(), date );
      long millis = until <= from ? 0
          : resourceCalendar.workingMillisBetween( DateTime.ofSerialMilliseconds( from ),
              DateTime.ofSerialMilliseconds( until ) );
      long target100 = state.m_fixedWork.millis() * 100;
      int units100 = assignment.m_cap100;
      if ( millis > ( target100 - 1 ) / units100 )
        return null;

      long possible100 = millis * units100;
      String available = personHours( possible100 );
      String target = personHours( target100 );
      var cap = BigDecimal.valueOf( units100, 2 ).stripTrailingZeros();
      Object assignmentText = state.m_task.getValue( Task.FIELD.Resources.ordinal() );
      var chain = new StringBuilder().append( state.m_taskNumber );
      for ( LatestBound step = bound; step.link() != null; step = step.next() )
        chain.append( " → " ).append( step.successor() );
      Utils.trace( "SCHEDULE capacity shortfall", chain, assignmentText, "cap", cap, "available", available, "target",
          target, "from", earliest, "by", bound.date() );

      long shortage = target100 - possible100;
      long minute100 = 100L * Time.MILLIS_PER_MINUTE;
      String amount = shortage < 60 * minute100 && shortage % minute100 == 0
          ? shortage / minute100 + ( shortage == minute100 ? " minute of work" : " minutes of work" )
          : personHours( shortage ) + " person-hours";
      return taskLabel( state ) + " is " + amount + " short by " + warningDate( bound.date() )
          + ", even without other bookings. Add capacity or move the fixed start.\n" + assignmentText + " at "
          + cap.toPlainString() + " units can supply at most " + available + " of " + target + " person-hours from "
          + warningDate( earliest ) + ".";
    }

    /************************************* independentStartFloor ***********************************/
    private DateTime independentStartFloor( TaskState state )
    {
      // ignore allocation-dependent bounds so the available work window can only become larger
      if ( state.m_enteredStart != null )
        return state.m_enteredStart;
      DateTime floor = m_planStart;
      if ( state.m_predecessors != null )
      {
        m_budget.reserveIntervalWork( state.m_predecessors.length );
        for ( Dependency link : state.m_predecessors )
        {
          if ( !DependencyBounds.supportsLatestDate( link ) )
            continue;

          TaskState source = m_statesByTask.get( link.task );
          boolean usesStart = link.type.usesPredecessorStart();
          // an entered boundary cannot move even if validating its prerequisites required allocation
          boolean fixed = usesStart ? source.m_enteredStart != null : source.m_enteredFinish != null;
          if ( !fixed && !isIndependentBoundary( source, link.type ) )
            continue;

          DateTime start = source.m_startValidated ? source.m_timing.getStart() : null;
          DateTime finish = source.m_timing.getRoundedEnd();
          if ( ( usesStart ? start : finish ) != null )
          {
            DateTime required = DependencyBounds.calculateRequiredDate( link, start, finish, m_calendar,
                DateTime.MAX_VALUE );
            if ( required != null )
              floor = laterDate( floor, required );
          }
        }
      }
      return floor;
    }

    /********************************************** day ********************************************/
    private DayType day( Calendar calendar, Date date )
    {
      // charge project and resource calendar visits to the diagnostic budget only
      m_budget.reserveCalendarVisit();
      return calendar.getDayType( date );
    }

    /***************************************** personHours *****************************************/
    private String personHours( long work100 )
    {
      // format hundredths of a resource-millisecond without rounding a small positive shortage to zero
      return BigDecimal.valueOf( work100 )
          .divide( BigDecimal.valueOf( 100 * Time.MILLIS_PER_HOUR ), 12, RoundingMode.HALF_UP ).stripTrailingZeros()
          .toPlainString();
    }
  }

  // one admitted summary bound and the leaf selected to supply a finish, if necessary
  private record SummaryBound( DateTime required, Task witness, DateTime leafBound, DateTime workStart )
  {
  }

  // incoming links on the same boundary must be admitted together
  private record SummaryEndpoint( int row, boolean start )
  {
  }

  // candidate finish floor with an optional conservative start for a fixed-work witness
  private record SummaryCandidate( DateTime floor, boolean lateStart )
  {
  }

  // retain why a link is pending independently of its message
  private enum SummaryIssueKind
  {
    WAITING, UNAVAILABLE, HORIZON, RANGE, CONFLICT, BUDGET
  }

  private record SummaryIssue( SummaryIssueKind kind, String message )
  {
  }

  // attach actual task blockers and cutoff evidence to the candidate that produced them
  private record SummaryReplay( StagedResults<TaskResult> staged, Map<Task, SummaryLinks.Link> startBlockers,
      Set<Task> horizonFailures )
  {
  }

  /*************************************** stageSummaryLinks *************************************/
  private StagedResults<TaskResult> stageSummaryLinks( DateTime limit )
  {
    // retain a coherent fallback while trying summary constraints against private allocations
    var pending = new LinkedHashMap<SummaryEndpoint, SummaryIssue>();
    var accepted = new LinkedHashMap<SummaryLinks.Link, SummaryBound>();
    var attempts = new LinkedHashMap<SummaryEndpoint, Integer>();
    var groups = new LinkedHashMap<SummaryEndpoint, List<SummaryLinks.Link>>();
    for ( SummaryLinks.Link link : m_summaryLinks.links() )
    {
      var endpoint = new SummaryEndpoint( link.target(), link.dependency().type.constrainsSuccessorStart() );
      groups.computeIfAbsent( endpoint, key -> new ArrayList<>() ).add( link );
    }
    for ( var entry : groups.entrySet() )
      pending.put( entry.getKey(), new SummaryIssue( SummaryIssueKind.WAITING,
          m_summaryLinks.text( entry.getValue().getFirst() ) + " awaits validation" ) );
    var selected = replaySummaryLinks( limit, groups, accepted, pending ).staged();
    boolean changed;
    do
    {
      changed = false;
      for ( var entry : groups.entrySet() )
      {
        List<SummaryLinks.Link> links = entry.getValue();
        if ( m_workBudget.getStopReason() != null )
          break;
        if ( accepted.containsKey( links.getFirst() ) )
          continue;
        SummaryLinks.Link strongest = null;
        SummaryLinks.Link checking = links.getFirst();
        DateTime source = null;
        DateTime required = null;
        SummaryIssue issue = null;
        try
        {
          // wait for all source boundaries before deciding which link supplies the strongest bound
          for ( SummaryLinks.Link link : links )
          {
            checking = link;
            DateTime observed = summarySource( link, selected.results() );
            if ( observed == null )
            {
              issue = new SummaryIssue( SummaryIssueKind.UNAVAILABLE,
                  m_summaryLinks.text( link ) + " is waiting for task " + link.source()
                      + ( link.dependency().type.usesPredecessorStart() ? " to start." : " to finish." ) );
              break;
            }
            DateTime bound = summaryRequired( link, observed, limit );
            if ( bound == null )
            {
              issue = new SummaryIssue( SummaryIssueKind.HORIZON,
                  linkLimitReason( m_summaryLinks.text( link ), limit ) );
              break;
            }
            if ( required == null || bound.toSerialMilliseconds() > required.toSerialMilliseconds() )
            {
              strongest = link;
              source = observed;
              required = bound;
            }
          }
          if ( issue == null )
          {
            checking = strongest;
            var trial = trySummaryLink( entry.getKey(), groups, strongest, source, required, limit, selected, accepted,
                pending, attempts );
            if ( trial != null )
            {
              selected = trial;
              changed = true;
            }
          }
        }
        catch ( ArithmeticException failure )
        {
          issue = new SummaryIssue( SummaryIssueKind.RANGE,
              m_summaryLinks.text( checking ) + " moves the date out of range. Check its offset." );
        }
        catch ( TaskFailure failure )
        {
          issue = new SummaryIssue( SummaryIssueKind.BUDGET,
              "Could not verify " + m_summaryLinks.text( checking ) + ".\n" + failure.getMessage() );
        }
        if ( issue != null )
          pending.put( entry.getKey(), issue );
      }
    }
    while ( changed && !pending.isEmpty() && m_workBudget.getStopReason() == null );

    if ( pending.isEmpty() )
      return selected;

    String stop = m_workBudget.getStopReason();
    if ( stop != null )
      pending.replaceAll(
          ( endpoint, issue ) -> issue.kind() == SummaryIssueKind.CONFLICT || issue.kind() == SummaryIssueKind.BUDGET
              ? issue
              : new SummaryIssue( SummaryIssueKind.BUDGET,
                  "Could not verify " + m_summaryLinks.text( groups.get( endpoint ).getFirst() ) + ".\n" + stop ) );
    var results = new IdentityHashMap<>( selected.results() );
    for ( var entry : pending.entrySet() )
    {
      SummaryEndpoint endpoint = entry.getKey();
      Task target = m_summaryLinks.task( endpoint.row() );
      boolean start = endpoint.start();
      String reason = entry.getValue().message();
      explainSummaryFailure( results, target, start, reason );
      if ( start && m_summaryLinks.hierarchy().hasChildren( endpoint.row() ) )
        for ( Task leaf : m_summaryLinks.leaves( endpoint.row() ) )
          explainSummaryFailure( results, leaf, true, reason );
    }
    return new StagedResults<>( Collections.unmodifiableMap( results ),
        new TaskFailure( pending.firstEntry().getValue().message() ), selected.allocations() );
  }

  /*************************************** trySummaryLink ****************************************/
  private StagedResults<TaskResult> trySummaryLink( SummaryEndpoint endpoint,
      Map<SummaryEndpoint, List<SummaryLinks.Link>> groups, SummaryLinks.Link strongest, DateTime source,
      DateTime required, DateTime limit, StagedResults<TaskResult> selected,
      Map<SummaryLinks.Link, SummaryBound> accepted, Map<SummaryEndpoint, SummaryIssue> pending,
      Map<SummaryEndpoint, Integer> attempts )
  {
    // try the current aggregate first, then each movable descendant in captured row order
    List<SummaryLinks.Link> links = groups.get( endpoint );
    Task target = m_summaryLinks.task( endpoint.row() );
    List<Task> leaves = m_summaryLinks.leaves( endpoint.row() );
    var witnesses = new ArrayList<Task>();
    witnesses.add( null );
    if ( !endpoint.start() )
      for ( Task leaf : leaves )
        if ( m_statesByTask.get( leaf ).m_enteredStart == null )
          witnesses.add( leaf );

    boolean fixedSource = !m_hasFixedWork || links.stream().allMatch( link -> m_summaryLinks.leaves( link.source() )
        .stream().allMatch( leaf -> m_statesByTask.get( leaf ).m_enteredFinish != null ) );
    String prefix = m_summaryLinks.text( strongest );
    String requiredDate = warningDate( required );
    String fixedConflict = null;
    if ( endpoint.start() && fixedSource )
      for ( Task leaf : leaves )
      {
        TaskState state = m_statesByTask.get( leaf );
        if ( state.m_enteredStart != null
            && state.m_enteredStart.toSerialMilliseconds() < required.toSerialMilliseconds() )
        {
          fixedConflict = taskLabel( state ) + " starts at " + warningDate( state.m_enteredStart ) + ". " + prefix
              + " needs " + requiredDate + " or later. Move the start or edit the link.";
          break;
        }
      }

    boolean horizon = false;
    StagedResults<TaskResult> observed = selected;
    for ( Task witness : witnesses )
    {
      var candidates = new ArrayList<SummaryCandidate>();
      candidates.add( new SummaryCandidate( required, false ) );
      if ( endpoint.start() && strongest.dependency().lag100ths < 0
          && source.toSerialMilliseconds() > required.toSerialMilliseconds() )
        candidates.add( new SummaryCandidate( source, false ) );

      for ( int index = 0; index < candidates.size(); index++ )
      {
        if ( attempts.merge( endpoint, 1, Integer::sum ) > MAX_LEAD_TRIALS )
        {
          var issue = new SummaryIssue( SummaryIssueKind.BUDGET,
              "Could not verify " + prefix + ". Check the linked tasks." );
          pending.put( endpoint, issue );
          return null;
        }
        m_workBudget.reserveIntervalWork( Math.max( 1, m_orderedTasks.size() ) );
        SummaryCandidate candidate = candidates.get( index );
        DateTime floor = candidate.floor();
        DateTime leafBound = witness == null ? null : summaryLeafFinish( strongest, witness, floor );
        DateTime workStart = null;
        if ( witness != null )
          workStart = candidate.lateStart() ? leafBound : summaryWorkStart( observed, witness, leafBound );
        var proposal = new SummaryBound( floor, witness, leafBound, workStart );
        links.forEach( link -> accepted.put( link, proposal ) );
        SummaryReplay replay;
        try
        {
          m_summaryTrialCount++;
          replay = replaySummaryLinks( limit, groups, accepted, pending );
        }
        finally
        {
          links.forEach( accepted::remove );
        }
        if ( m_workBudget.getStopReason() != null )
          return null;
        var trial = replay.staged();
        observed = trial;

        if ( fixedConflict != null && sameSummarySources( links, selected.results(), trial.results() )
            && verifiesSummaryLinks( accepted, selected.results(), trial.results(), limit ) )
        {
          // descendants that do meet the floor keep their verified work
          var issue = new SummaryIssue( SummaryIssueKind.CONFLICT, fixedConflict );
          links.forEach( link -> accepted.put( link, proposal ) );
          pending.put( endpoint, issue );
          return trial;
        }

        boolean verified = true;
        DateTime actual = trial.results().get( target ).timing().getRoundedEnd();
        for ( SummaryLinks.Link link : links )
        {
          DateTime effective = summarySource( link, trial.results() );
          DateTime shifted = effective == null ? null : summaryRequired( link, effective, limit );
          if ( shifted == null || !meetsSummaryLink( link, shifted, trial.results() )
              && !awaitsOverlappingStart( link, shifted, replay, links ) )
          {
            verified = false;
            if ( shifted == null && effective != null )
              horizon = true;
            if ( shifted != null && shifted.toSerialMilliseconds() > floor.toSerialMilliseconds() )
            {
              var shiftedCandidate = new SummaryCandidate( shifted, false );
              if ( !candidates.contains( shiftedCandidate ) )
                candidates.add( shiftedCandidate );
            }
          }
        }
        if ( verified && verifiesSummaryLinks( accepted, selected.results(), trial.results(), limit ) )
        {
          links.forEach( link -> accepted.put( link, proposal ) );
          pending.remove( endpoint );
          return trial;
        }

        if ( !endpoint.start() && witnesses.size() == 1 && fixedSource && actual != null
            && actual.toSerialMilliseconds() < required.toSerialMilliseconds()
            && leaves.stream().allMatch( leaf -> !m_statesByTask.get( leaf ).hasPositiveWorkTarget() )
            && sameSummarySources( links, selected.results(), trial.results() ) )
        {
          var issue = new SummaryIssue( SummaryIssueKind.CONFLICT, "Finish " + warningDate( actual ) + " is before "
              + requiredDate + ", the earliest finish for " + prefix + ". Change the dates or link." );
          pending.put( endpoint, issue );
          return null;
        }
        if ( workStart != null && !candidate.lateStart()
            && workStart.toSerialMilliseconds() < leafBound.toSerialMilliseconds() )
          candidates.add( new SummaryCandidate( floor, true ) );
        horizon |= replay.horizonFailures().contains( witness == null ? target : witness );
      }
    }
    String reason = horizon ? linkLimitReason( prefix, limit )
        : "Could not verify " + prefix + ". Check the linked tasks.";
    var issue = new SummaryIssue( horizon ? SummaryIssueKind.HORIZON : SummaryIssueKind.BUDGET, reason );
    pending.put( endpoint, issue );
    return null;
  }

  /************************************* sameSummarySources **************************************/
  private boolean sameSummarySources( List<SummaryLinks.Link> links, Map<Task, TaskResult> previous,
      Map<Task, TaskResult> replayed )
  {
    // fixed dates can lose validation when the replay changes a prerequisite's allocation
    for ( SummaryLinks.Link link : links )
    {
      DateTime before = summarySource( link, previous );
      DateTime after = summarySource( link, replayed );
      if ( before == null || after == null || before.toSerialMilliseconds() != after.toSerialMilliseconds() )
        return false;
    }
    return true;
  }

  /************************************* awaitsOverlappingStart **********************************/
  private boolean awaitsOverlappingStart( SummaryLinks.Link link, DateTime required, SummaryReplay replay,
      List<SummaryLinks.Link> group )
  {
    // a start may still await another floor or a finish constraint on an ASAP leaf
    if ( !link.dependency().type.constrainsSuccessorStart() )
      return false;
    boolean waiting = false;
    for ( Task leaf : m_summaryLinks.leaves( link.target() ) )
    {
      var timing = replay.staged().results().get( leaf ).timing();
      if ( timing.getStart() != null && timing.getStartStatus() == null )
      {
        if ( timing.getStart().toSerialMilliseconds() < required.toSerialMilliseconds() )
          return false;
      }
      else
      {
        var blocker = replay.startBlockers().get( leaf );
        if ( blocker == null || group.contains( blocker ) )
          return false;
        waiting = true;
      }
    }
    return waiting;
  }

  /*************************************** summaryWorkStart **************************************/
  private DateTime summaryWorkStart( StagedResults<TaskResult> selected, Task witness, DateTime finish )
  {
    // suggest a floor for ASAP fixed work from the span of a previously measured execution
    TaskState state = m_statesByTask.get( witness );
    if ( !state.hasPositiveWorkTarget() )
      return null;
    var known = selected.results().get( witness ).timing();
    if ( known.getStartStatus() != null || known.getStart() == null || known.getEnd() == null )
      return finish;
    long threshold = FinishBoundStart.normalThreshold(
        Math.min( finish.toSerialMilliseconds(), m_planStart.toSerialMilliseconds() ), finish.toSerialMilliseconds(),
        state.m_rounding );
    long span = known.getEnd().toSerialMilliseconds() - known.getStart().toSerialMilliseconds();
    return DateTime.ofSerialMilliseconds( Math.max( m_planStart.toSerialMilliseconds(), threshold - span ) );
  }

  /************************************* replaySummaryLinks **************************************/
  private SummaryReplay replaySummaryLinks( DateTime limit, Map<SummaryEndpoint, List<SummaryLinks.Link>> groups,
      Map<SummaryLinks.Link, SummaryBound> accepted, Map<SummaryEndpoint, SummaryIssue> pending )
  {
    // apply the shared bound or blocker once per target boundary, even with many incoming links
    var profile = new SummaryProfile();
    for ( var entry : groups.entrySet() )
    {
      SummaryEndpoint endpoint = entry.getKey();
      SummaryLinks.Link link = entry.getValue().getFirst();
      Task target = m_summaryLinks.task( endpoint.row() );
      boolean start = endpoint.start();
      SummaryBound bound = accepted.get( link );
      if ( bound != null )
      {
        if ( start )
          for ( Task leaf : m_summaryLinks.leaves( endpoint.row() ) )
            profile.m_starts.merge( leaf, bound.required(), TaskDateCalculation::laterDate );
        if ( bound.witness() != null )
        {
          if ( bound.workStart() != null )
            profile.m_starts.merge( bound.witness(), bound.workStart(), TaskDateCalculation::laterDate );
          else
            profile.m_finishes.merge( bound.witness(), bound.leafBound(), TaskDateCalculation::laterDate );
        }
      }
      else
      {
        String reason = pending.get( endpoint ).message();
        if ( start )
        {
          var blocked = new SummaryProfile.Blocked( link, reason );
          for ( Task leaf : m_summaryLinks.leaves( endpoint.row() ) )
            profile.m_blocked.putIfAbsent( leaf, blocked );
          profile.m_startIssues.putIfAbsent( target, reason );
        }
        else if ( m_summaryLinks.hierarchy().hasChildren( endpoint.row() ) )
          profile.m_finishIssues.putIfAbsent( target, reason );
        else
          profile.m_finishBlocked.putIfAbsent( target, new SummaryProfile.Blocked( link, reason ) );
      }
    }
    var trial = new TaskDateCalculation( this, m_orderedTasks, m_namedResources, new ReplayCandidate( null, Set.of() ),
        new SummaryCalculation( m_summaries ), profile, m_workBudget );
    var staged = trial.stagePlanResults( trial.admitResultsWithProject( limit ) );
    for ( TaskState state : trial.m_orderedTasks )
    {
      if ( !state.m_startValidated && state.m_failure instanceof SummaryBlockFailure blocked )
        profile.m_startBlockers.put( state.m_task, blocked.m_link );
      if ( state.m_failure != null && state.m_failure.m_kind == FailureKind.HORIZON )
        profile.m_horizonFailures.add( state.m_task );
    }
    return new SummaryReplay( staged, profile.m_startBlockers, profile.m_horizonFailures );
  }

  /*************************************** summarySource *****************************************/
  private DateTime summarySource( SummaryLinks.Link link, Map<Task, TaskResult> results )
  {
    // an entered or diagnostic date supplies a link only after its own boundary validates
    var timing = results.get( m_summaryLinks.task( link.source() ) ).timing();
    return link.dependency().type.usesPredecessorStart() ? timing.getStartStatus() == null ? timing.getStart() : null
        : timing.getRoundedEnd();
  }

  /************************************** summaryRequired ****************************************/
  private DateTime summaryRequired( SummaryLinks.Link link, DateTime source, DateTime limit )
  {
    // stop a negative offset at a lower bound shared by every descendant
    DateTime floor = m_planStart;
    boolean lead = link.dependency().lag100ths < 0;
    if ( lead )
      for ( Task leaf : m_summaryLinks.leaves( link.target() ) )
      {
        DateTime entered = m_statesByTask.get( leaf ).m_enteredStart;
        if ( entered != null && entered.toSerialMilliseconds() < floor.toSerialMilliseconds() )
          floor = entered;
      }
    DateTime required = shiftDependencyBoundary( link.dependency(), source, floor, limit );
    return required == null && lead ? floor : required;
  }

  /************************************* summaryLeafFinish ***************************************/
  private DateTime summaryLeafFinish( SummaryLinks.Link link, Task witness, DateTime required )
  {
    // undo each ancestor's rounding, in order from the target summary to the witness leaf
    var parents = new ArrayList<Integer>();
    for ( int row = m_statesByTask.get( witness ).m_taskNumber; row != link.target(); )
    {
      row = m_summaryLinks.hierarchy().getParentIndex( row );
      parents.add( row );
    }
    long threshold = required.toSerialMilliseconds();
    for ( int row : parents.reversed() )
    {
      long low = Math.min( threshold, m_planStart.toSerialMilliseconds() );
      threshold = FinishBoundStart.normalThreshold( low, threshold, m_summaries.rounding( row ) );
    }
    return DateTime.ofSerialMilliseconds( threshold );
  }

  /************************************** meetsSummaryLink ***************************************/
  private boolean meetsSummaryLink( SummaryLinks.Link link, DateTime required, Map<Task, TaskResult> results )
  {
    // test only the validated target boundary against this candidate's shifted source
    var timing = results.get( m_summaryLinks.task( link.target() ) ).timing();
    DateTime boundary = link.dependency().type.constrainsSuccessorStart()
        ? timing.getStartStatus() == null ? timing.getStart() : null
        : timing.getRoundedEnd();
    return boundary != null && boundary.toSerialMilliseconds() >= required.toSerialMilliseconds();
  }

  /************************************* verifiesSummaryLinks *************************************/
  private boolean verifiesSummaryLinks( Map<SummaryLinks.Link, SummaryBound> accepted, Map<Task, TaskResult> previous,
      Map<Task, TaskResult> results, DateTime limit )
  {
    // reject changes that invalidate earlier bounds in the same allocation pass
    for ( SummaryLinks.Link link : accepted.keySet() )
    {
      DateTime source = summarySource( link, results );
      DateTime required = source == null ? null : summaryRequired( link, source, limit );
      if ( required == null )
        return false;
      if ( !meetsSummaryLink( link, required, results ) )
      {
        if ( !link.dependency().type.constrainsSuccessorStart()
            || meetsSummaryLink( link, accepted.get( link ).required(), previous ) )
          return false;
        for ( Task leaf : m_summaryLinks.leaves( link.target() ) )
        {
          var timing = results.get( leaf ).timing();
          if ( timing.getStartStatus() == null && timing.getStart() != null
              && timing.getStart().toSerialMilliseconds() < required.toSerialMilliseconds() )
            return false;
        }
      }
    }
    return true;
  }

  /************************************* explainSummaryFailure ***********************************/
  private static void explainSummaryFailure( Map<Task, TaskResult> results, Task task, boolean start, String reason )
  {
    // replace a fallback placeholder without changing any verified dates or credits
    TaskResult staged = results.get( task );
    var timing = staged.timing();
    if ( timing.getRoundedEnd() != null || start && timing.getStartStatus() == null )
      return;
    var explained = new TaskTiming( timing.getStart(), timing.getEnd(), start ? reason : timing.getStartStatus(),
        reason, null );
    results.put( task, new TaskResult( explained, staged.values(), staged.warnings() ) );
  }

  /************************************* calculateTaskStart **************************************/
  private DateTime calculateTaskStart( TaskState state, DateTime limit )
  {
    // evaluate the start using only validated predecessor boundaries
    return calculateTaskStart( state, limit, Set.of() );
  }

  /************************************* calculateTaskStart **************************************/
  private DateTime calculateTaskStart( TaskState state, DateTime limit, Set<TaskState> trialStartsAtLimit )
  {
    // optionally test provisional starts at the current boundary without releasing dependency signals
    DateTime candidate = state.m_enteredStart == null ? m_planStart : state.m_enteredStart;
    if ( m_summaryProfile != null )
    {
      var blocked = m_summaryProfile.m_blocked.get( state.m_task );
      if ( blocked != null )
        throw new SummaryBlockFailure( blocked );
      DateTime bound = m_summaryProfile.m_starts.get( state.m_task );
      if ( bound != null && candidate.toSerialMilliseconds() < bound.toSerialMilliseconds() )
      {
        if ( state.m_enteredStart != null )
          throw new TaskFailure( "Task " + state.m_taskNumber + ": Start is fixed at " + warningDate( candidate )
              + ". A summary link needs " + warningDate( bound ) + " or later. Move the start or edit the link." );
        candidate = bound;
      }
    }
    // a contention trial can postpone ordinary ASAP work, including tasks without predecessors
    if ( m_postponement != null && state.m_task == m_postponement.blocker().m_task )
      candidate = laterDate( candidate, m_postponement.floor() );

    if ( state.m_predecessors == null )
      return applySummaryFinishFloor( state, candidate, limit );

    boolean deferredWork = state.m_deferredFinishLinks != null && state.hasPositiveWorkTarget();
    if ( deferredWork && !m_trialBookings.contains( state.m_taskNumber ) )
      throw new TaskFailure( "Task " + state.m_taskNumber + ": Could not verify the finish for link "
          + dependencyLinkText( state.m_deferredFinishLinks.getFirst() ) + ". Check the linked tasks." );

    if ( state.m_resourceLeads != null && m_trialStarts == null )
    {
      state.m_pendingResourceLead = true;
      Dependency lead = state.m_resourceLeads.getFirst();
      throw new TaskFailure( "Task " + state.m_taskNumber + ": Could not verify the overlap for link "
          + dependencyLinkText( lead ) + ". Check the linked tasks." );
    }

    // the profile supplies an eligibility floor; productive allocation determines an ASAP start
    if ( state.m_enteredStart == null && ( deferredWork || state.m_resourceLeads != null ) )
      candidate = laterDate( candidate, m_trialStarts.getOrDefault( state.m_taskNumber, candidate ) );

    for ( Dependency dependency : state.m_predecessors )
    {
      if ( !dependency.type.constrainsSuccessorStart() )
        continue;
      TaskState predecessor = m_statesByTask.get( dependency.task );
      if ( state.m_resourceLeads != null && dependency.lag100ths < 0
          && !isIndependentBoundary( predecessor, dependency.type ) )
        continue;

      DateTime bound = calculateDependencyBound( state, predecessor, dependency, candidate, limit, trialStartsAtLimit );
      if ( bound != null && bound.toSerialMilliseconds() > candidate.toSerialMilliseconds() )
      {
        if ( state.m_enteredStart != null )
          throw new FixedStartFailure(
              "Task " + state.m_taskNumber + ": Start is fixed at " + warningDate( state.m_enteredStart ) + ". Link "
                  + dependencyLinkText( dependency ) + " needs " + warningDate( bound )
                  + " or later. Move the start or edit the link.\nPredecessor: " + taskLabel( predecessor ) + ".",
              bound );
        candidate = bound;
      }
    }
    return applySummaryFinishFloor( state, candidate, limit );
  }

  /************************************ applySummaryFinishFloor **********************************/
  private DateTime applySummaryFinishFloor( TaskState state, DateTime start, DateTime limit )
  {
    // invert a candidate's finish constraint through the ordinary duration and rounding rules
    if ( m_summaryProfile == null || state.m_enteredStart != null || state.hasPositiveWorkTarget() )
      return start;
    var blocked = m_summaryProfile.m_finishBlocked.get( state.m_task );
    if ( blocked != null )
      throw new SummaryBlockFailure( blocked );
    DateTime finish = m_summaryProfile.m_finishes.get( state.m_task );
    if ( finish == null || finish.toSerialMilliseconds() <= start.toSerialMilliseconds() )
      return start;
    if ( state.m_fixedWork != null )
      return DateTime.ofSerialMilliseconds( FinishBoundStart.normalThreshold( start.toSerialMilliseconds(),
          finish.toSerialMilliseconds(), state.m_rounding ) );
    return FinishBoundStart.earliest( start, finish, state.m_duration, state.m_durationMillis, state.m_rounding, limit,
        m_calendar );
  }

  /************************************ calculateDependencyBound *********************************/
  private DateTime calculateDependencyBound( TaskState state, TaskState predecessor, Dependency dependency,
      DateTime floor, DateTime limit, Set<TaskState> trialStartsAtLimit )
  {
    // shift the validated source boundary within the successor's floor and the calculation horizon
    boolean usesStart = dependency.type.usesPredecessorStart();
    DateTime provisionalStart = usesStart && trialStartsAtLimit.contains( predecessor ) ? limit : null;
    DateTime boundary = validatedDependencySource( predecessor, dependency, provisionalStart );
    DateTime bound;
    try
    {
      bound = shiftDependencyBoundary( dependency, boundary, floor, limit );
    }
    catch ( ArithmeticException failure )
    {
      // identify the lag that overflowed while retaining the stored-range failure
      throw new TaskFailure( "Task " + state.m_taskNumber + ": Link " + dependencyLinkText( dependency )
          + " moves the date out of range. Check its offset.", failure );
    }
    if ( bound == null && dependency.lag100ths >= 0 )
    {
      String reason = linkLimitReason( "Link " + dependencyLinkText( dependency ), limit );
      throw new TaskFailure( "Task " + state.m_taskNumber + ": " + reason, FailureKind.HORIZON );
    }
    return bound;
  }

  /************************************ shiftDependencyBoundary **********************************/
  private DateTime shiftDependencyBoundary( Dependency dependency, DateTime boundary, DateTime floor, DateTime limit )
  {
    // a lead below the floor is already satisfied; a lag beyond the horizon cannot be verified
    boolean lead = dependency.lag100ths < 0;
    long source = boundary.toSerialMilliseconds();
    if ( lead ? source <= floor.toSerialMilliseconds() : source > limit.toSerialMilliseconds() )
      return null;

    boolean usesStart = dependency.type.usesPredecessorStart();
    return DependencyBounds.calculateRequiredDate( dependency, usesStart ? boundary : null, usesStart ? null : boundary,
        m_calendar, lead ? floor : limit );
  }

  /************************************ validatedDependencySource *******************************/
  private DateTime validatedDependencySource( TaskState predecessor, Dependency dependency, DateTime provisionalStart )
  {
    // read the required boundary, allowing a provisional start only in a timeline trial
    if ( dependency.type.usesPredecessorStart() )
    {
      if ( provisionalStart != null )
        return provisionalStart;
      if ( predecessor.m_startValidated )
        return predecessor.m_timing.getStart();
      throw waitingFor( predecessor, dependency );
    }

    DateTime finish = predecessor.m_timing == null ? null : predecessor.m_timing.getRoundedEnd();
    if ( finish == null )
      throw waitingFor( predecessor, dependency );
    return finish;
  }

  /***************************************** waitingFor ******************************************/
  private TaskFailure waitingFor( TaskState predecessor, Dependency dependency )
  {
    // preserve the original blocker and show only this task's link in the details
    String summary = predecessor.m_failure instanceof PrerequisiteFailure waiting
        ? TaskTiming.statusSummary( waiting.getMessage() )
        : "Waiting for " + taskLabel( predecessor ) + " to "
            + ( dependency.type.usesPredecessorStart() ? "start." : "finish." );
    return new PrerequisiteFailure( summary + "\nPredecessor link: " + dependencyLinkText( dependency ) + "." );
  }

  /***************************************** taskLabel *******************************************/
  private static String taskLabel( TaskState state )
  {
    // use the task name and row so the user can find the source of the warning
    return state.m_task.getValue( Task.FIELD.Title.ordinal() ) + " (task " + state.m_taskNumber + ")";
  }

  /************************************** completionLimitReason *********************************/
  private static String completionLimitReason( String reason, DateTime limit )
  {
    // the storage maximum stands in for an automatic run with no user-selected date limit
    if ( DateTime.MAX_VALUE.equals( limit ) )
      return reason + " within the supported date range.";
    return reason + " by " + warningDate( limit ) + ".";
  }

  /**************************************** linkLimitReason **************************************/
  private static String linkLimitReason( String link, DateTime limit )
  {
    // name a real date limit when supplied and describe the stored range for an automatic run
    String boundary = DateTime.MAX_VALUE.equals( limit ) ? "outside the supported range"
        : "after " + warningDate( limit );
    return link + " needs a date " + boundary + ". Check the predecessor dates and offset.";
  }

  /************************************** roundingRangeReason ************************************/
  static String roundingRangeReason( String row, DateTime normalFinish )
  {
    // retain the normal finish as report detail when it is within the visible date range
    String reason = row + ": End rounding puts the finish out of range. Use finer rounding or clear it.";
    if ( DateTime.MAX_VALUE.equals( normalFinish ) )
      return reason;
    return reason + "\nNormal finish: " + warningDate( normalFinish ) + ".";
  }

  /**************************************** warningDate ******************************************/
  static String warningDate( DateTime date )
  {
    // omit seconds for minute-precision dates and retain extra precision when it matters
    if ( date.getDate().getYear() > 0 && date.toSerialMilliseconds() % Time.MILLIS_PER_MINUTE == 0 )
      return date.format( "yyyy-MM-dd HH:mm" );
    return date.toString();
  }

  /************************************** calculateFinishBound ***********************************/
  private FinishBound calculateFinishBound( TaskState state, DateTime start, DateTime limit )
  {
    // find the strongest finish bound above the start floor, retaining the first link when bounds tie
    DateTime required = start;
    Dependency strongest = null;
    for ( Dependency dependency : state.m_finishDependencies )
    {
      TaskState predecessor = m_statesByTask.get( dependency.task );
      DateTime bound = calculateDependencyBound( state, predecessor, dependency, start, limit, Set.of() );
      if ( bound != null && bound.toSerialMilliseconds() > required.toSerialMilliseconds() )
      {
        required = bound;
        strongest = dependency;
      }
    }

    return strongest == null ? null : new FinishBound( required, strongest );
  }

  /********************************* calculateFinishConstrainedTiming *****************************/
  private void calculateFinishConstrainedTiming( TaskState state, DateTime floor, FinishBound bound, DateTime limit )
  {
    // verify the inverse start with ordinary forward completion before exposing any of the window
    DateTime start = FinishBoundStart.earliest( floor, bound.date(), state.m_duration, state.m_durationMillis,
        state.m_rounding, limit, m_calendar );
    double[] fraction = state.m_duration.getUnit() == Unit.DAYS && state.m_resourceSearches > 0 ? new double[] { 1.0 }
        : null;
    DateTime normalFinish = state.m_durationMillis < 0 && state.m_duration.getUnit() != Unit.DAYS
        ? ElapsedDateShift.shift( start, state.m_duration )
        : advanceWorkingDuration( state, start, limit, fraction == null ? null : value -> fraction[0] = value );
    if ( normalFinish == null || normalFinish.toSerialMilliseconds() > limit.toSerialMilliseconds() )
      throw new TaskFailure( completionLimitReason( "Task " + state.m_taskNumber + ": Finish required by link "
          + dependencyLinkText( bound.dependency() ) + " wasn't reached", limit ), FailureKind.HORIZON );

    DateTime finish = roundTaskFinish( state, normalFinish );
    if ( finish.toSerialMilliseconds() < bound.date().toSerialMilliseconds() )
      throw new IllegalStateException( "Inverse start failed forward verification for task " + state.m_taskNumber );

    state.m_startValidated = true;
    if ( fraction != null )
      state.m_finishFraction = fraction[0];

    // a horizon inside the rounding hold still leaves the verified productive window available
    state.m_failure = roundedFinishFailure( state, finish, limit );
    stageDatesAndReservation( state, start, normalFinish, state.m_failure == null ? finish : null, normalFinish,
        limit );
  }

  /**************************************** dependencyLinkText ****************************************/
  private String dependencyLinkText( Dependency dependency )
  {
    // identify the predecessor and signed offset using the same link notation as the task table
    var text = new StringBuilder();
    dependency.appendTo( text, m_statesByTask.get( dependency.task ).m_taskNumber, false );
    return text.toString();
  }

  /************************************ calculateNormalFinish ************************************/
  private DateTime calculateNormalFinish( TaskState state, DateTime start, DateTime limit )
  {
    // retain normal completion independently from the later rounding phase
    if ( state.m_enteredFinish != null )
      return state.m_enteredFinish;
    if ( state.m_fixedWork != null && !state.hasPositiveWorkTarget() )
      return start;

    DateTime candidateFinish;
    if ( state.m_durationMillis >= 0 || state.m_duration.getUnit() == Unit.DAYS )
      candidateFinish = advanceWorkingDuration( state, start, limit,
          state.m_resourceSearches > 0 && state.m_duration.getUnit() == Unit.DAYS
              ? fraction -> state.m_finishFraction = fraction
              : null );
    else
      try
      {
        candidateFinish = ElapsedDateShift.shift( start, state.m_duration );
      }
      catch ( ArithmeticException failure )
      {
        // an elapsed finish beyond the stored range still leaves a valid work window through the horizon
        throw new DurationCutoff(
            "Task " + state.m_taskNumber + ": Date is out of range. Check the dates and duration.", failure,
            FailureKind.TASK );
      }
    if ( candidateFinish == null || candidateFinish.toSerialMilliseconds() > limit.toSerialMilliseconds() )
    {
      // a bounded search can establish work up to the horizon without establishing completion
      throw new DurationCutoff(
          completionLimitReason( "Task " + state.m_taskNumber + ": Finish wasn't reached", limit ), null,
          FailureKind.HORIZON );
    }
    return candidateFinish;
  }

  /************************************* advanceWorkingDuration **********************************/
  private DateTime advanceWorkingDuration( TaskState state, DateTime start, DateTime limit,
      DoubleConsumer fractionalCompletion )
  {
    // advance the ordinary target with exact weighted progress or working milliseconds
    if ( state.m_duration.getUnit() == Unit.DAYS )
      return fractionalCompletion == null
          ? m_calendar.advanceEquivalentDays( start, state.m_duration.getQuantity(), limit )
          : m_calendar.advanceEquivalentDays( start, state.m_duration.getQuantity(), limit, fractionalCompletion );
    return m_calendar.advanceWorkingMillis( start, state.m_durationMillis, Direction.FORWARD, limit );
  }

  /*********************************** calculateRoundedFinish ************************************/
  private static DateTime calculateRoundedFinish( TaskState state, DateTime normalFinish, DateTime limit )
  {
    // make a rounded finish available to successors only after its horizon check succeeds
    DateTime roundedFinish = roundTaskFinish( state, normalFinish );
    TaskFailure failure = roundedFinishFailure( state, roundedFinish, limit );
    if ( failure != null )
      throw failure;
    return roundedFinish;
  }

  /**************************************** roundTaskFinish **************************************/
  private static DateTime roundTaskFinish( TaskState state, DateTime normalFinish )
  {
    // identify rounding when it overflows after an otherwise valid normal finish
    try
    {
      return EndRounding.roundUp( normalFinish, state.m_rounding );
    }
    catch ( ArithmeticException failure )
    {
      throw new TaskFailure( roundingRangeReason( "Task " + state.m_taskNumber, normalFinish ), failure );
    }
  }

  /************************************* roundedFinishFailure ************************************/
  private static TaskFailure roundedFinishFailure( TaskState state, DateTime roundedFinish, DateTime limit )
  {
    // report a horizon inside the rounding hold while allowing the caller to retain verified work
    if ( roundedFinish.toSerialMilliseconds() > limit.toSerialMilliseconds() )
      return new TaskFailure(
          "Task " + state.m_taskNumber + ": End rounding pushes the finish past " + warningDate( limit )
              + ". Use finer rounding or clear it.\nRounded finish: " + warningDate( roundedFinish ) + ".",
          FailureKind.HORIZON );
    return null;
  }

  /****************************************** orderTasks *****************************************/
  private static List<TaskState> orderTasks( Tasks tasks, int taskCount, IdentityHashMap<Task, TaskState> statesByTask,
      Map<Task, Integer> summaryRows )
  {
    // order schedulable tasks by predecessor readiness, descending priority and ascending task number
    // graph readiness does not establish that the predecessor dates are available
    List<TaskState> states = createTaskStates( tasks, taskCount, statesByTask, summaryRows );
    linkTaskStates( states, statesByTask, summaryRows );

    // queue graph-ready tasks by descending priority and then ascending task index
    var ready = new PriorityQueue<TaskState>( Math.max( 1, states.size() ), STATE_ORDER );
    for ( TaskState state : states )
      if ( state.m_incoming == 0 )
        ready.add( state );

    // remove each best graph-ready task and release its successors
    var ordered = new ArrayList<TaskState>( states.size() );
    while ( !ready.isEmpty() )
    {
      TaskState state = ready.remove();
      ordered.add( state );

      if ( state.m_successors != null )
        for ( TaskState successor : state.m_successors )
          if ( --successor.m_incoming == 0 )
            ready.add( successor );
    }

    // an unprocessed task can depend on a loop without belonging to it
    if ( ordered.size() != states.size() )
      throw new InvalidStructure( dependencyLoop( states, statesByTask ) );

    return ordered;
  }

  /**************************************** dependencyLoop **************************************/
  private static String dependencyLoop( List<TaskState> states, Map<Task, TaskState> statesByTask )
  {
    // follow unprocessed predecessors until a repeated task identifies the actual loop
    TaskState current = states.stream().filter( state -> state.m_incoming > 0 ).findFirst().orElseThrow();
    var path = new ArrayList<Integer>();
    var positions = new IdentityHashMap<TaskState, Integer>();
    while ( !positions.containsKey( current ) )
    {
      positions.put( current, path.size() );
      path.add( current.m_taskNumber );
      for ( Dependency link : current.m_predecessors )
      {
        TaskState predecessor = statesByTask.get( link.task );
        if ( predecessor.m_incoming > 0 )
        {
          current = predecessor;
          break;
        }
      }
    }

    // omit tasks leading to the loop and limit the text for long loops
    int first = positions.get( current );
    int count = path.size() - first;
    if ( count == 1 )
      return "Task " + current.m_taskNumber + " forms a dependency loop with itself. Remove that link.";

    int shown = Math.min( count, 5 );
    var rows = new StringBuilder().append( path.get( first ) );
    for ( int index = 1; index < shown; index++ )
      rows.append( ", " ).append( path.get( first + index ) );
    if ( count > shown )
      rows.append( ", and " ).append( count - shown ).append( " more" );
    return "Task links form a dependency loop involving tasks " + rows + ". Change one of their links.";
  }

  /************************************** createTaskStates ***************************************/
  private static List<TaskState> createTaskStates( Tasks tasks, int taskCount,
      IdentityHashMap<Task, TaskState> statesByTask, Map<Task, Integer> summaryRows )
  {
    // create scheduling states for nonblank leaves, preserving their original task numbers
    var states = new ArrayList<TaskState>( taskCount );

    for ( int index = 1; index < tasks.size(); index++ )
    {
      Task task = tasks.get( index );
      if ( task.isBlank() )
        continue;
      Integer summaryRow = summaryRows.get( task );
      if ( summaryRow != null && summaryRow == index )
        continue;

      TaskState state = new TaskState( task, index );
      if ( summaryRow != null || task == tasks.get( 0 ) || statesByTask.putIfAbsent( task, state ) != null )
        throw new InvalidStructure( "Task " + index + " is repeated. Remove the duplicate row." );
      states.add( state );
    }

    return states;
  }

  /*************************************** linkTaskStates ****************************************/
  private static void linkTaskStates( List<TaskState> states, IdentityHashMap<Task, TaskState> statesByTask,
      Map<Task, Integer> summaryRows )
  {
    // capture the same predecessor links used to build incoming counts and successor links
    // all states must exist before linking so predecessors can appear later in the task list
    for ( TaskState state : states )
    {
      var predecessors = state.m_task.getPredecessors();
      if ( predecessors == null || predecessors.size() == 0 )
        continue;

      var leafLinks = new Dependency[predecessors.size()];
      int leafCount = 0;
      for ( int index = 0; index < predecessors.size(); index++ )
      {
        var dependency = predecessors.get( index );
        TaskState predecessor = dependency == null ? null : statesByTask.get( dependency.task );
        if ( predecessor == null )
        {
          Integer summaryRow = dependency == null ? null : summaryRows.get( dependency.task );
          if ( summaryRow != null && summaryRow > 0 )
            continue;
          if ( summaryRow != null )
            throw new InvalidInput( "The project row can't be used in a dependency." );
          throw new InvalidStructure( "Task " + state.m_taskNumber + " links to a blank or missing task." );
        }

        leafLinks[leafCount++] = dependency;

        // allocate successor storage only for tasks that need it
        if ( predecessor.m_successors == null )
          predecessor.m_successors = new ArrayList<>( 2 );
        predecessor.m_successors.add( state );
        state.m_incoming++;
      }
      if ( leafCount > 0 )
        state.m_predecessors = leafCount == leafLinks.length ? leafLinks : Arrays.copyOf( leafLinks, leafCount );
    }
  }

}
