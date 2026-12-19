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

package rjc.jplanner.plan.resources;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import rjc.jplanner.Main;
import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.resources.Resource.FIELD;
import rjc.jplanner.plan.resources.Resource.InitialsInputs;
import rjc.table.Utils;

/*************************************************************************************************/
/************************** Holds the complete list of plan resources ****************************/
/*************************************************************************************************/

public class Resources extends ArrayList<Resource>
{
  public static final int     MAX_SAVED_ROWS        = 1_000_000;                        // maximum stored extent including blank rows and Unassigned

  private static final long   serialVersionUID      = Main.VERSION.hashCode();

  private static final int    INITIALS              = FIELD.Initials.ordinal();
  private static final int    NAME                  = FIELD.Name.ordinal();
  private static final int    ORG                   = FIELD.Organisation.ordinal();
  private static final int    GROUP                 = FIELD.Group.ordinal();
  private static final int    ROLE                  = FIELD.Role.ordinal();
  private static final int    ALIAS                 = FIELD.Alias.ordinal();
  private static final int    START                 = FIELD.Start.ordinal();
  private static final int    END                   = FIELD.End.ordinal();
  private static final int    CALENDAR              = FIELD.Calendar.ordinal();
  private static final int    AVAILABLE             = FIELD.Available.ordinal();

  private static final int[]  INITIALS_CLASH_FIELDS = { NAME, ORG, GROUP, ROLE, ALIAS };

  private WeakReference<Plan> m_weakPlan;
  private ResourceLookup      m_lookup;

  // saved identity or tag that conflicts with another row's initials
  public record TagConflict( int row, FIELD field, String tag, int otherRow )
  {
  }

  /**************************************** constructor ******************************************/
  public Resources( Plan plan )
  {
    // hold plan weakly so does not prevent garbage collection of plan
    m_weakPlan = new WeakReference<>( plan );
    m_lookup = new ResourceLookup();
  }

  /***************************************** initialise ******************************************/
  public void initialise()
  {
    // initialise list with default resources
    clear();
    for ( int count = 0; count <= 10; count++ )
      add( new Resource() );

    // setup special resource 0 (resource used for work tasks when no other resources assigned or available)
    get( 0 ).setValue( INITIALS, "[UNASSIGNED]", true );
    m_lookup.invalidate();
  }

  /*************************************** getNotNullCount ***************************************/
  public int getNotNullCount()
  {
    // return number of not-null resources in plan (skipping special resource 0)
    int count = 0;
    for ( int index = 1; index < size(); index++ )
      if ( !get( index ).isBlank() )
        count++;

    return count;
  }

  /*************************************** findTagConflicts **************************************/
  public static List<TagConflict> findTagConflicts( Map<Integer, Resource> rows )
  {
    // enforce the editor's initials and text-field rules against the whole saved table
    var conflicts = new ArrayList<TagConflict>();
    var initials = new HashMap<String, Integer>();
    Resource unassigned = rows.get( 0 );
    if ( unassigned != null && !unassigned.isBlank() )
      initials.put( unassigned.getInitials(), 0 );
    for ( var entry : rows.entrySet() )
    {
      int row = entry.getKey();
      String tag = entry.getValue().getInitials();
      if ( row == 0 || tag == null )
        continue;
      Integer other = initials.putIfAbsent( tag, row );
      if ( other != null )
      {
        conflicts.add( new TagConflict( row, FIELD.Initials, tag, other ) );
        if ( other != 0 )
          conflicts.add( new TagConflict( other, FIELD.Initials, tag, row ) );
      }
    }

    // group tags can overlap, but a group must not take another resource's initials
    for ( var entry : rows.entrySet() )
      for ( int field : INITIALS_CLASH_FIELDS )
      {
        String tag = (String) entry.getValue().getValue( field );
        Integer other = tag == null ? null : initials.get( tag );
        if ( other != null && !other.equals( entry.getKey() ) )
          conflicts.add( new TagConflict( entry.getKey(), FIELD.values()[field], tag, other ) );
      }
    return conflicts;
  }

  /***************************************** installRows *****************************************/
  public void installRows( int count, Map<Integer, Resource> rows )
  {
    // install verified sparse rows without applying interactive defaults to their fields
    if ( count < 1 || count > MAX_SAVED_ROWS )
      throw new IllegalArgumentException( "Unsupported resource table size " + count );
    for ( var entry : rows.entrySet() )
    {
      Objects.checkIndex( entry.getKey(), count );
      Objects.requireNonNull( entry.getValue(), "resource" );
    }

    ensureCapacity( count );
    clear();
    for ( int row = 0; row < count; row++ )
    {
      Resource resource = rows.get( row );
      add( resource == null ? new Resource() : resource );
    }
    m_lookup.invalidate();
  }

  /****************************************** setValue *******************************************/
  public String setValue( int resourceIndex, int field, Object newValue, boolean commit )
  {
    // validate or apply a resource edit and update retained results when scheduling inputs change
    String cleanValue = newValue == null ? "" : Utils.clean( newValue.toString() );

    // reject values that clash with existing initials
    if ( isInitialsClashField( field ) )
    {
      String clash = findClash( cleanValue, INITIALS, -1, "Value clashes with the Initials of resource " );
      if ( clash != null )
        return clash;
    }

    Resource resource = get( resourceIndex );
    Object before = resource.getValue( field );
    boolean clearsInputs = false;

    // reject duplicate initials or initials that clash with existing resource text fields
    if ( field == INITIALS )
    {
      String clash = findClash( cleanValue, INITIALS, resourceIndex, "Initials are already used by resource " );
      if ( clash != null )
        return clash;

      for ( int clashField : INITIALS_CLASH_FIELDS )
      {
        clash = findClash( cleanValue, clashField, resourceIndex,
            "Initials clash with the " + FIELD.values()[clashField] + " of resource " );
        if ( clash != null )
          return clash;
      }

      if ( commit )
      {
        String oldInitials = resource.getInitials();

        if ( resource.setValue( field, newValue, false ) == null )
        {
          if ( newValue == null )
          {
            // when clearing initials, also clear start, end, and calendar
            clearsInputs = resource.getValue( START ) != null || resource.getValue( END ) != null
                || resource.getCalendar() != null;
            resource.setValue( START, null, true );
            resource.setValue( END, null, true );
            resource.setValue( CALENDAR, null, true );
          }
          else if ( oldInitials == null )
          {
            // when setting initials from null, also set default calendar and availability
            Plan plan = m_weakPlan.get();
            resource.setValue( CALENDAR, plan.getDefaultCalendar(), true );
            resource.setValue( AVAILABLE, 1.0, true );
          }
        }
      }
    }

    // delegate to resource to set value, and return any error message
    String problem = resource.setValue( field, newValue, commit );
    if ( problem != null || !commit )
      return problem;

    if ( ResourceLookup.isTagField( field ) )
      m_lookup.invalidate();
    Plan plan = m_weakPlan.get();
    if ( field == INITIALS && before != null && resource.isBlank()
        && plan.getScheduleOutcome() != Plan.ScheduleOutcome.NONE )
      plan.resetCalculatedResults();
    if ( field != FIELD.Comment.ordinal() && field != FIELD.Cost.ordinal()
        && ( clearsInputs || !Objects.equals( before, resource.getValue( field ) ) ) )
      plan.scheduleInputsChanged();
    return null;
  }

  /************************************* restoreInitialsInputs ***********************************/
  public void restoreInitialsInputs( int row, Resource resource, InitialsInputs inputs )
  {
    // replay on the original resource and update lookup and scheduling after restoring all inputs
    if ( get( row ) != resource )
      throw new IllegalStateException( "Resource initials history no longer matches the plan" );

    if ( resource.getInitialsInputs().equals( inputs ) )
      return;

    boolean wasBlank = resource.isBlank();
    resource.restoreInitialsInputs( inputs );
    m_lookup.invalidate();

    Plan plan = m_weakPlan.get();
    if ( !wasBlank && resource.isBlank() && plan.getScheduleOutcome() != Plan.ScheduleOutcome.NONE )
      plan.resetCalculatedResults();
    plan.scheduleInputsChanged();
  }

  /****************************************** findClash ******************************************/
  private String findClash( String value, int field, int resourceIndex, String message )
  {
    // return message + index if value clashes with value of field in resource at index
    for ( int index = 0; index < size(); index++ )
      if ( index != resourceIndex && value.equals( get( index ).getValue( field ) ) )
        return message + index;

    return null;
  }

  /************************************ isInitialsClashField *************************************/
  private static boolean isInitialsClashField( int field )
  {
    // return true if field must not clash with initials
    for ( int clashField : INITIALS_CLASH_FIELDS )
      if ( field == clashField )
        return true;

    return false;
  }

  /****************************************** findByTag ******************************************/
  public List<Resource> findByTag( String tag )
  {
    // delegate to resource lookup to return list of resources that use specified tag
    return m_lookup.findByTag( this, tag );
  }

  /*************************************** invalidateLookup **************************************/
  public void invalidateLookup()
  {
    // invalidate the resource lookup cache
    m_lookup.invalidate();
  }

}
